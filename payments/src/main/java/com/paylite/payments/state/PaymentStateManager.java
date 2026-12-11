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

        Map<PaymentStatus, PaymentState> registry =
                new EnumMap<>(PaymentStatus.class);

        for (PaymentState state : paymentStates) {

            if (registry.putIfAbsent(
                    state.getStatus(), state) != null) {

                throw new IllegalStateException(
                        "Duplicate payment state: " + state.getStatus()
                );
            }
        }

        this.states = Map.copyOf(registry);
    }

    private PaymentState getState(Payment payment) {

        PaymentState state = states.get(payment.getStatus());

        if (state == null) {
            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "INVALID_PAYMENT_STATUS",
                    "Operation not supported in current payment status."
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
}