package com.paylite.payments.service;

import com.paylite.payments.dto.CancelPaymentResponse;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.repository.PaymentRepository;
import com.paylite.payments.state.PaymentStateManager;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentCancellationService {

  private static final Logger LOGGER = LoggerFactory.getLogger(PaymentCancellationService.class);

  private final PaymentRepository paymentRepository;
  private final PaymentStateManager paymentStateManager;

  /**
   * Initializes the dependencies required for payment cancellation.
   */
  public PaymentCancellationService(PaymentRepository paymentRepository, PaymentStateManager paymentStateManager) {
    this.paymentRepository = paymentRepository;
    this.paymentStateManager = paymentStateManager;
  }

  /**
   * Cancels an eligible merchant-owned payment.
   */
  @Transactional
  public CancelPaymentResponse cancelPayment(UUID merchantId, UUID paymentId) {
    LOGGER.debug("Payment cancellation requested: merchantId={}, paymentId={}", merchantId, paymentId);

    // Lock the payment to prevent concurrent confirmation or cancellation.
    Payment payment = paymentRepository.findByIdAndMerchantIdForUpdate(paymentId, merchantId)
        .orElseThrow(() -> new PaymentException(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND",
            "Payment not found: " + paymentId));

    // Validate and perform cancellation through the current payment state.
    paymentStateManager.cancel(payment);

    paymentRepository.save(payment);

    LOGGER.debug("Payment cancellation prepared for commit: paymentId={}, status={}", paymentId, payment.getStatus());

    return new CancelPaymentResponse(payment.getId(), payment.getStatus());
  }
}