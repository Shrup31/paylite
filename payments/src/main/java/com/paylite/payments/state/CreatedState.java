package com.paylite.payments.state;

import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import org.springframework.stereotype.Component;

@Component
public class CreatedState implements PaymentState {

    @Override
    public PaymentStatus getStatus() {
        return PaymentStatus.CREATED;
    }

    @Override
    public void authorize(Payment payment) {
        payment.setStatus(PaymentStatus.AUTHORIZED);
    }

    @Override
    public void fail(Payment payment) {
        payment.setStatus(PaymentStatus.FAILED);
    }
}