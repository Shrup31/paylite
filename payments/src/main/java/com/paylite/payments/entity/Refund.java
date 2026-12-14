package com.paylite.payments.entity;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "refunds")
public class Refund {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "payment_id", nullable = false)
    private Payment payment;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal fee;

    @Column(name = "net_amount", nullable = false,
            precision = 19, scale = 4)
    private BigDecimal netAmount;

    @Column(name = "ledger_reference", nullable = false)
    private UUID ledgerReference;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Refund() {
    }

    public Refund(
            UUID id,
            Payment payment,
            BigDecimal amount,
            String currency,
            BigDecimal fee,
            BigDecimal netAmount,
            UUID ledgerReference,
            Instant createdAt
    ) {
        this.id = id;
        this.payment = payment;
        this.amount = amount;
        this.currency = currency;
        this.fee = fee;
        this.netAmount = netAmount;
        this.ledgerReference = ledgerReference;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public Payment getPayment() {
        return payment;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public BigDecimal getFee() {
        return fee;
    }

    public BigDecimal getNetAmount() {
        return netAmount;
    }

    public UUID getLedgerReference() {
        return ledgerReference;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}