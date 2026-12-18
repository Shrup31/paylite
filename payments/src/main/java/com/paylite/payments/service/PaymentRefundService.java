package com.paylite.payments.service;

import com.paylite.payments.dto.RefundRequest;
import com.paylite.payments.dto.RefundResponse;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class PaymentRefundService {

  private static final Logger LOGGER = LoggerFactory.getLogger(PaymentRefundService.class);

  private final RefundReservationService reservationService;
  private final RefundExecutionService executionService;

  /**
   * Initializes the services required for refund processing.
   */
  public PaymentRefundService(RefundReservationService reservationService, RefundExecutionService executionService) {
    this.reservationService = reservationService;
    this.executionService = executionService;
  }

  /**
   * Coordinates refund reservation and execution.
   */
  public RefundResponse refundPayment(UUID merchantId, UUID paymentId, RefundRequest request, String idempotencyKey) {

    LOGGER.debug("Payment refund requested: merchantId={}, paymentId={}", merchantId, paymentId);

    reservationService.reserveRefund(merchantId, paymentId, request.amount(), idempotencyKey);

    LOGGER.debug("Refund reservation stage completed: paymentId={}", paymentId);

    RefundResponse response = executionService.executeRefund(merchantId, paymentId, request.amount(), idempotencyKey);

    LOGGER.info("Payment refund workflow completed: merchantId={}, paymentId={}", merchantId, paymentId);

    return response;
  }
}