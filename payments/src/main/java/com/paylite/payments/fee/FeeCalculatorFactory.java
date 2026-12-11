package com.paylite.payments.fee;

import com.paylite.payments.exception.PaymentException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class FeeCalculatorFactory {

    private final Map<String, FeeCalculator> calculators;

    public FeeCalculatorFactory(
            List<FeeCalculator> feeCalculators
    ) {

        Map<String, FeeCalculator> registry =
                new HashMap<>();

        for (FeeCalculator calculator : feeCalculators) {

            String method = calculator.getSupportedMethod();

            if (registry.putIfAbsent(method, calculator) != null) {
                throw new IllegalStateException(
                        "Duplicate fee calculator: " + method
                );
            }
        }

        this.calculators = Map.copyOf(registry);
    }

    public FeeCalculator getCalculator(String method) {

        FeeCalculator calculator = calculators.get(method);

        if (calculator == null) {
            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "UNSUPPORTED_PAYMENT_METHOD",
                    "Unsupported payment method."
            );
        }

        return calculator;
    }
}