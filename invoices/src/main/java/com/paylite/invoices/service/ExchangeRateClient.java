package com.paylite.invoices.service;

import java.math.BigDecimal;

public interface ExchangeRateClient {

    BigDecimal fetchRateToInr(String currency);
}
