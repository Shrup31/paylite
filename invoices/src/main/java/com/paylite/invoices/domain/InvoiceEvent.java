package com.paylite.invoices.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "invoice_events")
public class InvoiceEvent {

    @Id
    private UUID id;

    @Column(name = "invoice_id", nullable = false)
    private UUID invoiceId;

    @Column(name = "event_type", nullable = false, length = 48)
    private String eventType;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(length = 500)
    private String details;

    protected InvoiceEvent() {
    }

    public InvoiceEvent(UUID invoiceId, String eventType, String details) {
        this.id = UUID.randomUUID();
        this.invoiceId = invoiceId;
        this.eventType = eventType;
        this.details = details;
        this.occurredAt = Instant.now();
    }
}
