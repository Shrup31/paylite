package com.paylite.payments.service;

import com.paylite.payments.dto.ConfirmPaymentRequest;
import com.paylite.payments.dto.ConfirmPaymentResponse;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class PaymentConfirmationService {

  private static final Logger LOGGER = LoggerFactory.getLogger(PaymentConfirmationService.class);

  private final PaymentAuthorizationService authorizationService;
  private final PaymentCaptureService captureService;

  /**
   * Initializes the services required for payment confirmation.
   */
  public PaymentConfirmationService(PaymentAuthorizationService authorizationService,
      PaymentCaptureService captureService) {
    this.authorizationService = authorizationService;
    this.captureService = captureService;
  }

  /**
   * Coordinates authorization and capture as independent transactions.
   */
  public ConfirmPaymentResponse confirmPayment(UUID merchantId, UUID paymentId, ConfirmPaymentRequest request,
      String idempotencyKey) {

    LOGGER.debug("Payment confirmation requested: merchantId={}, paymentId={}", merchantId, paymentId);

    authorizationService.authorizePayment(merchantId, paymentId, request, idempotencyKey);

    LOGGER.debug("Authorization stage completed: paymentId={}", paymentId);

    ConfirmPaymentResponse response = captureService.capturePayment(merchantId, paymentId, idempotencyKey);

    LOGGER.info("Payment confirmation completed: merchantId={}, paymentId={}, status={}",
        merchantId, paymentId, response.getStatus());

    return response;
  }
}