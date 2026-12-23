package com.paylite.payments.dto;

import java.util.UUID;
import com.paylite.payments.entity.PaymentStatus;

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