package com.paylite.payments.state;

import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.exception.PaymentException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

@Component
public class PaymentStateManager {

    private final Map<PaymentStatus, PaymentState> states;

    public PaymentStateManager(List<PaymentState> paymentStates) {

        // Register each state implementation against its payment status.
        Map<PaymentStatus, PaymentState> stateMap =
                new EnumMap<>(PaymentStatus.class);
        //An EnumMap is a specialized Java map designed for enum keys.
        for (PaymentState state : paymentStates) {

            // Prevent multiple implementations for the same payment status.
            if (stateMap.putIfAbsent(state.getStatus(), state) != null) {
                throw new IllegalStateException(
                        "Duplicate payment state: " + state.getStatus()
                );
            }
        }

        // Prevent modification of the state registry after initialization.
        this.states = Map.copyOf(stateMap);
    }

    // Resolve the state implementation based on the current payment status.
    private PaymentState getState(Payment payment) {
        PaymentState state = states.get(payment.getStatus());

        if (state == null) {
            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "INVALID_PAYMENT_STATUS",
                    "Unsupported payment status: " + payment.getStatus()
            );
        }

        return state;
    }

    public void authorize(Payment payment) {
        getState(payment).authorize(payment);
    }

    public void capture(Payment payment) {
        getState(payment).capture(payment);
    }

    public void fail(Payment payment) {
        getState(payment).fail(payment);
    }

    public void cancel(Payment payment) {
        getState(payment).cancel(payment);
    }

    public void partialRefund(Payment payment) {
        getState(payment).partialRefund(payment);
    }

    public void fullRefund(Payment payment) {
        getState(payment).fullRefund(payment);
    }
}