package com.paylite.payments.state;

import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.exception.PaymentException;
import org.springframework.http.HttpStatus;

public interface PaymentState {

    PaymentStatus getStatus();

    default void authorize(Payment payment) {
        throw invalidTransition("authorize");
    }

    default void capture(Payment payment) {
        throw invalidTransition("capture");
    }

    default void fail(Payment payment) {
        throw invalidTransition("fail");
    }

    private PaymentException invalidTransition(String action) {
        return new PaymentException(
                HttpStatus.CONFLICT,
                "INVALID_PAYMENT_STATUS",
                "Cannot " + action +
                        " a payment in " + getStatus() + " status."
        );
    }
}