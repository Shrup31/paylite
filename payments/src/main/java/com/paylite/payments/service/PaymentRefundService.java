package com.paylite.payments.service;

import com.paylite.payments.dto.RefundRequest;
import com.paylite.payments.dto.RefundResponse;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.entity.Refund;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.ledger.LedgerClient;
import com.paylite.payments.repository.PaymentRepository;
import com.paylite.payments.repository.RefundRepository;
import com.paylite.payments.state.PaymentStateManager;
import com.paylite.payments.util.RequestFingerprint;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
public class PaymentRefundService {

    private final PaymentRepository paymentRepository;
    private final RefundRepository refundRepository;
    private final IdempotencyService idempotencyService;
    private final PaymentStateManager stateManager;
    private final LedgerClient ledgerClient;
    private final Clock clock;

    public PaymentRefundService(
            PaymentRepository paymentRepository,
            RefundRepository refundRepository,
            IdempotencyService idempotencyService,
            PaymentStateManager stateManager,
            LedgerClient ledgerClient,
            Clock clock
    ) {
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
        this.idempotencyService = idempotencyService;
        this.stateManager = stateManager;
        this.ledgerClient = ledgerClient;
        this.clock = clock;
    }

    @Transactional
    public RefundResponse refundPayment(
            UUID merchantId,
            UUID paymentId,
            RefundRequest request,
            String idempotencyKey
    ) {

        // Lock the payment to prevent concurrent excessive refunds.
        Payment payment = paymentRepository
                .findByIdAndMerchantIdForUpdate(paymentId, merchantId)
                .orElseThrow(() -> new PaymentException(
                        HttpStatus.NOT_FOUND,
                        "PAYMENT_NOT_FOUND",
                        "Payment not found."
                ));

        BigDecimal amount = request.amount();

        // Validate the amount before processing the refund.
        if (amount == null
                || amount.signum() <= 0
                || amount.stripTrailingZeros().scale() > 2) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_REFUND_AMOUNT",
                    "Refund amount must be positive with at most two decimal places."
            );
        }

        amount = amount.setScale(2, RoundingMode.UNNECESSARY);

        String fingerprint = RequestFingerprint.forRefund(
                paymentId,
                amount
        );

        // Return the original response for an identical retry.
        Optional<RefundResponse> existingResponse =
                idempotencyService.findExistingResponse(
                        merchantId,
                        idempotencyKey,
                        IdempotencyOperation.REFUND,
                        fingerprint,
                        RefundResponse.class
                );

        if (existingResponse.isPresent()) {
            return existingResponse.get();
        }

        // Only captured or partially refunded payments are refundable.
        if (payment.getStatus() != PaymentStatus.CAPTURED
                && payment.getStatus() != PaymentStatus.PARTIALLY_REFUNDED) {

            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "INVALID_PAYMENT_STATUS",
                    "Payment is not eligible for a refund."
            );
        }

        BigDecimal capturedAmount = payment.getAmount()
                .setScale(2, RoundingMode.UNNECESSARY);

        BigDecimal alreadyRefunded = refundRepository
                .sumRefundedAmount(paymentId)
                .setScale(2, RoundingMode.UNNECESSARY);

        BigDecimal remainingAmount =
                capturedAmount.subtract(alreadyRefunded);

        // Reject refunds exceeding the remaining captured amount.
        if (amount.compareTo(remainingAmount) > 0) {
            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "REFUND_AMOUNT_EXCEEDED",
                    "Refund exceeds the remaining refundable amount."
            );
        }

        BigDecimal totalRefunded = alreadyRefunded.add(amount);

        BigDecimal remainingRefundable =
                capturedAmount.subtract(totalRefunded);

        // Platform fees are non-refundable for full and partial refunds.
        BigDecimal fee = BigDecimal.ZERO.setScale(2);
        BigDecimal net = amount;

        UUID refundId = UUID.randomUUID();
        Instant createdAt = Instant.now(clock);

        // Apply the appropriate payment state transition.
        if (remainingRefundable.signum() == 0) {
            stateManager.fullRefund(payment);
        } else {
            stateManager.partialRefund(payment);
        }

        // Record the refund through the configured ledger client.
        UUID ledgerReference = ledgerClient.refund(
                refundId,
                paymentId,
                merchantId,
                payment.getCurrency(),
                amount,
                fee,
                net
        );

        Refund refund = new Refund(
                refundId,
                payment,
                amount,
                payment.getCurrency(),
                fee,
                net,
                ledgerReference,
                createdAt
        );

        refundRepository.save(refund);
        paymentRepository.save(payment);

        RefundResponse response = new RefundResponse(
                refundId,
                paymentId,
                amount,
                payment.getCurrency(),
                fee,
                net,
                totalRefunded,
                remainingRefundable,
                payment.getStatus(),
                createdAt
        );

        // Store the successful response for future retries.
        idempotencyService.saveResponse(
                idempotencyKey,
                IdempotencyOperation.REFUND,
                payment,
                fingerprint,
                response,
                HttpStatus.OK.value()
        );

        return response;
    }
}