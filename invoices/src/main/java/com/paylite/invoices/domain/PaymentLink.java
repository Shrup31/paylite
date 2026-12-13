package com.paylite.invoices.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "payment_links")
public class PaymentLink {

    @Id
    private UUID id;

    @Column(name = "invoice_id", nullable = false, unique = true)
    private UUID invoiceId;

    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected PaymentLink() {
    }

    public PaymentLink(UUID invoiceId, String tokenHash) {
        this.id = UUID.randomUUID();
        this.invoiceId = invoiceId;
        this.tokenHash = tokenHash;
        this.createdAt = Instant.now();
    }

    public UUID getInvoiceId() {
        return invoiceId;
    }
}
