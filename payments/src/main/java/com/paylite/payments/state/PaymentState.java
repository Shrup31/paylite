package com.paylite.payments.state;

import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.exception.PaymentException;
import org.springframework.http.HttpStatus;

public interface PaymentState {

    PaymentStatus getStatus();

    // Reject operations unless explicitly permitted by the current state.
    default void authorize(Payment payment) {
        throw invalidTransition("authorize");
    }

    default void capture(Payment payment) {
        throw invalidTransition("capture");
    }

    default void fail(Payment payment) {
        throw invalidTransition("fail");
    }

    default void cancel(Payment payment) {
        throw invalidTransition("cancel");
    }

    default void partialRefund(Payment payment) {
        throw invalidTransition("partially refund");
    }

    default void fullRefund(Payment payment) {
        throw invalidTransition("fully refund");
    }

    // Centralize error handling for illegal state transitions.
    private PaymentException invalidTransition(String action) {
        return new PaymentException(
                HttpStatus.CONFLICT,
                "INVALID_PAYMENT_STATUS",
                "Cannot " + action + " a payment in "
                        + getStatus() + " status."
        );
    }
}