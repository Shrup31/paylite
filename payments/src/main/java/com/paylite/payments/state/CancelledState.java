package com.paylite.payments.state;

import org.springframework.stereotype.Component;
import com.paylite.payments.entity.PaymentStatus;

// Prevent further state transitions once a payment is cancelled.
@Component
public class CancelledState implements PaymentState {

    @Override
    public PaymentStatus getStatus() {
        return PaymentStatus.CANCELLED;
    }
}