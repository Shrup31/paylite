package com.paylite.payments.fee;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

@Component
public class UpiFeeCalculator implements FeeCalculator {

    private static final BigDecimal RATE =
            new BigDecimal("0.005");

    @Override
    public String getSupportedMethod() {
        return "UPI";
    }

    @Override
    public BigDecimal calculate(BigDecimal amount) {

        return amount.multiply(RATE)
                .setScale(2, RoundingMode.HALF_UP);
    }
}