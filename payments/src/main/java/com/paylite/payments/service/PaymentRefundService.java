package com.paylite.payments.service;

import com.paylite.payments.dto.RefundRequest;
import com.paylite.payments.dto.RefundResponse;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class PaymentRefundService {

    private final RefundReservationService reservationService;
    private final RefundExecutionService executionService;

    public PaymentRefundService(
            RefundReservationService reservationService,
            RefundExecutionService executionService
    ) {
        this.reservationService = reservationService;
        this.executionService = executionService;
    }

    // Coordinates refund reservation and execution.
    public RefundResponse refundPayment(
            UUID merchantId,
            UUID paymentId,
            RefundRequest request,
            String idempotencyKey
    ) {

        reservationService.reserveRefund(
                merchantId,
                paymentId,
                request.amount(),
                idempotencyKey
        );

        return executionService.executeRefund(
                merchantId,
                paymentId,
                request.amount(),
                idempotencyKey
        );
    }
}