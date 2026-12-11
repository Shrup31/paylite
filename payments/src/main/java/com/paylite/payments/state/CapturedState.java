package com.paylite.payments.state;

import com.paylite.payments.entity.PaymentStatus;
import org.springframework.stereotype.Component;

@Component
public class CapturedState implements PaymentState {

    @Override
    public PaymentStatus getStatus() {
        return PaymentStatus.CAPTURED;
    }
}