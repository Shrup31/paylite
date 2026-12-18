package com.paylite.payments.state;

import com.paylite.payments.entity.Payment;
import org.springframework.stereotype.Component;
import com.paylite.payments.entity.PaymentStatus;

@Component
public class CreatedState implements PaymentState {

    @Override
    public PaymentStatus getStatus() {
        return PaymentStatus.CREATED;
    }

    /**
     * Move the payment to AUTHORIZED after successful network validation.
     */
    @Override
    public void authorize(Payment payment) {
        payment.setStatus(PaymentStatus.AUTHORIZED);
    }

    /**
     * Mark the payment as FAILED when network authorization is unsuccessful.
     */
    @Override
    public void fail(Payment payment) {
        payment.setStatus(PaymentStatus.FAILED);
    }

    /**
     * Allow cancellation before the payment is authorized.
     */
    @Override
    public void cancel(Payment payment) {
        payment.setStatus(PaymentStatus.CANCELLED);
    }
}