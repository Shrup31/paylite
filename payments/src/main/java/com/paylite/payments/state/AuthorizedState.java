package com.paylite.payments.state;

import com.paylite.payments.entity.Payment;
import org.springframework.stereotype.Component;
import com.paylite.payments.entity.PaymentStatus;

@Component
public class AuthorizedState implements PaymentState {

    @Override
    public PaymentStatus getStatus() {
        return PaymentStatus.AUTHORIZED;
    }

    /**
     * Allow payment capture only after successful authorization.
     */
    @Override
    public void capture(Payment payment) {
        payment.setStatus(PaymentStatus.CAPTURED);
    }
}