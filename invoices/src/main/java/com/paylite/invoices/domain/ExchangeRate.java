package com.paylite.invoices.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "exchange_rates")
public class ExchangeRate {

    @Id
    @Column(length = 3)
    private String currency;

    @Column(name = "inr_rate", nullable = false, precision = 19, scale = 8)
    private BigDecimal inrRate;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    protected ExchangeRate() {
    }

    public ExchangeRate(String currency, BigDecimal inrRate, Instant fetchedAt) {
        this.currency = currency;
        this.inrRate = inrRate;
        this.fetchedAt = fetchedAt;
    }

    public String getCurrency() {
        return currency;
    }

    public BigDecimal getInrRate() {
        return inrRate;
    }

    public Instant getFetchedAt() {
        return fetchedAt;
    }
}
