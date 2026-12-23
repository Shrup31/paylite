package com.paylite.payments.state;

import com.paylite.payments.entity.Payment;
import org.springframework.stereotype.Component;
import com.paylite.payments.entity.PaymentStatus;

@Component
public class CapturedState implements PaymentState {

    @Override
    public PaymentStatus getStatus() {
        return PaymentStatus.CAPTURED;
    }

    /**
     * Mark the payment as partially refunded when a refundable balance remains.
     */
    @Override
    public void partialRefund(Payment payment) {
        payment.setStatus(PaymentStatus.PARTIALLY_REFUNDED);
    }

    /**
     * Mark the payment as fully refunded when the entire captured amount is refunded.
     */
    @Override
    public void fullRefund(Payment payment) {
        payment.setStatus(PaymentStatus.REFUNDED);
    }
}