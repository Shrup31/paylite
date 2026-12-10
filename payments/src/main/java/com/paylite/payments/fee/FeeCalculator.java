package com.paylite.payments.fee;

import java.math.BigDecimal;

public interface FeeCalculator {

    String getSupportedMethod();

    BigDecimal calculate(BigDecimal amount);
}