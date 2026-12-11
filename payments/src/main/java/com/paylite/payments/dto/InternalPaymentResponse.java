
package com.paylite.payments.dto;

import com.paylite.payments.entity.PaymentStatus;

import java.util.UUID;

public class InternalPaymentResponse {

    private UUID paymentId;
    private PaymentStatus status;

    public UUID getPaymentId() {
        return paymentId;
    }

    public void setPaymentId(UUID paymentId) {
        this.paymentId = paymentId;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    public void setStatus(PaymentStatus status) {
        this.status = status;
    }
}
