package com.paylite.invoices.service;

import com.paylite.invoices.domain.ExchangeRate;
import com.paylite.invoices.repository.ExchangeRateRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;

@Service
public class ExchangeRateService {

    private static final Logger LOGGER = LoggerFactory.getLogger(ExchangeRateService.class);
    private final ExchangeRateRepository repository;
    private final ExchangeRateClient client;
    private final Duration cacheTtl;

    public ExchangeRateService(ExchangeRateRepository repository, ExchangeRateClient client,
                               @Value("${paylite.exchange.cache-ttl:PT1H}") Duration cacheTtl) {
        this.repository = repository;
        this.client = client;
        this.cacheTtl = cacheTtl;
    }

    @Transactional
    public RupeeAmount convert(String currency, BigDecimal amount) {
        if ("INR".equals(currency)) {
            return new RupeeAmount(amount.setScale(2, RoundingMode.HALF_UP), false);
        }
        Instant now = Instant.now();
        ExchangeRate cached = repository.findByCurrency(currency).orElse(null);
        if (cached != null && cached.getFetchedAt().plus(cacheTtl).isAfter(now)) {
            return quote(amount, cached.getInrRate(), false);
        }

        try {
            BigDecimal rate = client.fetchRateToInr(currency);
            if (rate == null || rate.signum() <= 0) {
                throw new RestClientException("Exchange-rate API returned a non-positive rate");
            }
            ExchangeRate fresh = repository.save(new ExchangeRate(currency, rate, now));
            return quote(amount, fresh.getInrRate(), false);
        } catch (RestClientException exception) {
            LOGGER.warn("Exchange-rate lookup failed for {}; trying last stored rate", currency);
            if (cached != null) {
                return quote(amount, cached.getInrRate(), true);
            }
            return new RupeeAmount(null, true);
        }
    }

    private RupeeAmount quote(BigDecimal amount, BigDecimal rate, boolean warning) {
        return new RupeeAmount(amount.multiply(rate).setScale(2, RoundingMode.HALF_UP), warning);
    }

    public record RupeeAmount(BigDecimal amount, boolean warning) {
    }
}
