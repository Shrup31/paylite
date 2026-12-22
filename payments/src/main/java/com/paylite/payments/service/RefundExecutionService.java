package com.paylite.payments.service;

import com.paylite.payments.dto.RefundResponse;
import com.paylite.payments.entity.IdempotencyKey;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.entity.Refund;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.integration.ledger.LedgerClient;
import com.paylite.payments.repository.PaymentRepository;
import com.paylite.payments.repository.RefundRepository;
import com.paylite.payments.state.PaymentStateManager;
import com.paylite.payments.util.RequestFingerprint;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RefundExecutionService {

  private static final Logger LOGGER = LoggerFactory.getLogger(RefundExecutionService.class);

  private final PaymentRepository paymentRepository;
  private final RefundRepository refundRepository;
  private final IdempotencyService idempotencyService;
  private final PaymentStateManager stateManager;
  private final LedgerClient ledgerClient;

  /**
   * Initializes the dependencies required for refund execution.
   */
  public RefundExecutionService(PaymentRepository paymentRepository, RefundRepository refundRepository,
      IdempotencyService idempotencyService, PaymentStateManager stateManager,
      LedgerClient ledgerClient) {
    this.paymentRepository = paymentRepository;
    this.refundRepository = refundRepository;
    this.idempotencyService = idempotencyService;
    this.stateManager = stateManager;
    this.ledgerClient = ledgerClient;
  }

  /**
   * Executes a reserved refund in an independent transaction.
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = DefinitiveRefundRejection.class)
  public RefundResponse executeRefund(UUID merchantId, UUID paymentId, BigDecimal amount, String idempotencyKey) {

    LOGGER.debug("Refund execution requested: merchantId={}, paymentId={}", merchantId, paymentId);

    Payment payment = paymentRepository.findByIdAndMerchantIdForUpdate(paymentId, merchantId)
        .orElseThrow(() -> new PaymentException(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND",
            "Payment not found."));

    amount = amount.setScale(2, RoundingMode.UNNECESSARY);

    String fingerprint = RequestFingerprint.forRefund(paymentId, amount);

    // Replay the original response for completed refunds.
    Optional<RefundResponse> existingResponse = idempotencyService.findExistingResponse(merchantId,
        idempotencyKey, IdempotencyOperation.REFUND, fingerprint, RefundResponse.class);

    if (existingResponse.isPresent()) {
      LOGGER.debug("Replaying completed refund response: paymentId={}", paymentId);

      return existingResponse.get();
    }

    // Retrieve the persistent refund reservation.
    IdempotencyKey operation = idempotencyService.findOperation(merchantId, idempotencyKey,
            IdempotencyOperation.REFUND, fingerprint)
        .orElseThrow(() -> new PaymentException(HttpStatus.CONFLICT, "REFUND_RESERVATION_REQUIRED",
            "Refund reservation is required."));

    if (!operation.isPending() || (payment.getStatus() != PaymentStatus.CAPTURED
        && payment.getStatus() != PaymentStatus.PARTIALLY_REFUNDED)) {

      throw new PaymentException(HttpStatus.CONFLICT, "INVALID_PAYMENT_STATUS",
          "Payment is not eligible for a refund.");
    }

    BigDecimal capturedAmount = payment.getAmount().setScale(2, RoundingMode.UNNECESSARY);

    BigDecimal alreadyRefunded = refundRepository.sumRefundedAmount(paymentId)
        .setScale(2, RoundingMode.UNNECESSARY);

    BigDecimal totalRefunded = alreadyRefunded.add(amount);

    BigDecimal remainingRefundable = capturedAmount.subtract(totalRefunded);

    // Revalidate the refundable balance under the payment lock.
    if (remainingRefundable.signum() < 0) {

      throw new PaymentException(HttpStatus.CONFLICT, "REFUND_AMOUNT_EXCEEDED",
          "Refund exceeds the remaining refundable amount.");
    }

    // Platform fees are non-refundable.
    BigDecimal fee = BigDecimal.ZERO.setScale(2);
    BigDecimal net = amount;

    // Reuse the reservation identifier for every Ledger retry.
    UUID refundId = operation.getId();

    UUID ledgerReference;

    LOGGER.debug("Requesting Ledger refund: paymentId={}, refundId={}", paymentId, refundId);

    try {
      ledgerReference = ledgerClient.refund(refundId, paymentId, merchantId, payment.getCurrency(), amount,
          fee, net);

    } catch (PaymentException exception) {

      if (exception.getStatus().value() == 422 && "INSUFFICIENT_BALANCE".equals(exception.getCode())) {

        LOGGER.warn("Ledger refund rejected: paymentId={}, refundId={}, code={}",
            paymentId, refundId, exception.getCode());

        idempotencyService.completeRefundRejection(operation, exception);

        throw new DefinitiveRefundRejection(exception);
      }

      throw exception;
    }

    Instant createdAt = Instant.now();

    LOGGER.debug("Ledger refund acknowledged: paymentId={}, refundId={}, ledgerReference={}",
        paymentId, refundId, ledgerReference);

    // Update the payment only after successful Ledger communication.
    if (remainingRefundable.signum() == 0) {
      stateManager.fullRefund(payment);
    } else {
      stateManager.partialRefund(payment);
    }

    Refund refund = new Refund(refundId, payment, amount, payment.getCurrency(), fee, net, ledgerReference,
        createdAt);

    refundRepository.save(refund);

    payment.setUpdatedAt(createdAt);
    paymentRepository.save(payment);

    RefundResponse response = new RefundResponse(refundId, paymentId, amount, payment.getCurrency(), fee, net,
        totalRefunded, remainingRefundable, payment.getStatus(), createdAt);

    // Complete the reservation in the same transaction as the refund.
    idempotencyService.completeOperation(operation, response, HttpStatus.OK.value());

    LOGGER.debug("Refund prepared for commit: paymentId={}, refundId={}, status={}",
        paymentId, refundId, payment.getStatus());

    return response;
  }

  // Commits only a persisted definitive rejection before returning its error.
  private static final class DefinitiveRefundRejection extends PaymentException {

    private DefinitiveRefundRejection(PaymentException exception) {
      super(exception.getStatus(), exception.getCode(), exception.getMessage());
    }
  }
}