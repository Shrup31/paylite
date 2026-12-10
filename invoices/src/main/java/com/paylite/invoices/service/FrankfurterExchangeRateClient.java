package com.paylite.invoices.service;

import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.util.Map;

@Component
public class FrankfurterExchangeRateClient implements ExchangeRateClient {

    private final RestClient restClient;

    public FrankfurterExchangeRateClient(@Qualifier("exchangeRateRestClient") RestClient exchangeRateRestClient) {
        this.restClient = exchangeRateRestClient;
    }

    @Override
    public BigDecimal fetchRateToInr(String currency) {
        ExchangeResponse response = restClient.get()
                .uri("/latest?from={currency}&to=INR", currency)
                .retrieve()
                .body(ExchangeResponse.class);
        if (response == null || response.rates() == null || response.rates().get("INR") == null) {
            throw new RestClientException("Exchange-rate API response did not contain an INR rate");
        }
        return response.rates().get("INR");
    }

    private record ExchangeResponse(Map<String, BigDecimal> rates) {
    }
}
