package com.paylite.payments.state;

import com.paylite.payments.entity.PaymentStatus;
import org.springframework.stereotype.Component;

// Prevent further state transitions once a payment has failed.
@Component
public class FailedState implements PaymentState {

    @Override
    public PaymentStatus getStatus() {
        return PaymentStatus.FAILED;
    }
}