package com.paylite.payments.state;

import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import org.springframework.stereotype.Component;

@Component
public class AuthorizedState implements PaymentState {

    @Override
    public PaymentStatus getStatus() {
        return PaymentStatus.AUTHORIZED;
    }

    @Override
    public void capture(Payment payment) {
        payment.setStatus(PaymentStatus.CAPTURED);
    }
}