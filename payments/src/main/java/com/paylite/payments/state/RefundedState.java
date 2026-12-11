package com.paylite.payments.state;

import com.paylite.payments.entity.PaymentStatus;
import org.springframework.stereotype.Component;

// Prevent further state transitions once a payment is fully refunded.
@Component
public class RefundedState implements PaymentState {

    @Override
    public PaymentStatus getStatus() {
        return PaymentStatus.REFUNDED;
    }
    //The refund state classes only manage status changes.
    //They do not validate refund amounts or process refund transactions yet.
}