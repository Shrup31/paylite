package com.paylite.payments.state;

import com.paylite.payments.entity.Payment;
import org.springframework.stereotype.Component;
import com.paylite.payments.entity.PaymentStatus;

@Component
public class PartiallyRefundedState implements PaymentState {

    @Override
    public PaymentStatus getStatus() {
        return PaymentStatus.PARTIALLY_REFUNDED;
    }

    /**
     * Allow additional partial refunds while a refundable balance remains.
     */
    @Override
    public void partialRefund(Payment payment) {
        payment.setStatus(PaymentStatus.PARTIALLY_REFUNDED);
    }

    /**
     * Mark the payment as fully refunded once the remaining balance is refunded.
     */
    @Override
    public void fullRefund(Payment payment) {
        payment.setStatus(PaymentStatus.REFUNDED);
    }
}