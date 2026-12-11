package com.paylite.payments.dto;

import com.paylite.payments.entity.PaymentStatus;

import java.util.UUID;

public class CancelPaymentResponse {

    private final UUID paymentId;
    private final PaymentStatus status;

    public CancelPaymentResponse(UUID paymentId, PaymentStatus status) {
        this.paymentId = paymentId;
        this.status = status;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public PaymentStatus getStatus() {
        return status;
    }
}