package com.paylite.payments.entity;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;


 //Stores the original result of an idempotent operation.
@Entity
@Table(name = "idempotency_keys")
public class IdempotencyKey {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "idempotency_key", nullable = false)
    private String key;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private IdempotencyOperation operation;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "payment_id", nullable = false)
    private Payment payment;

    @Column(name = "request_fingerprint", length = 64)
    private String requestFingerprint;

    @Column(name = "response_body",
            nullable = false, columnDefinition = "TEXT")
    private String responseBody;

    @Column(name = "http_status", nullable = false)
    private int httpStatus;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected IdempotencyKey() {
        // Required by JPA.
    }

    public IdempotencyKey(
            String key,
            IdempotencyOperation operation,
            Payment payment,
            String requestFingerprint,
            String responseBody,
            int httpStatus,
            Instant createdAt
    ) {
        this.key = key;
        this.operation = operation;
        this.payment = payment;
        this.requestFingerprint = requestFingerprint;
        this.responseBody = responseBody;
        this.httpStatus = httpStatus;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getKey() {
        return key;
    }

    public IdempotencyOperation getOperation() {
        return operation;
    }

    public Payment getPayment() {
        return payment;
    }

    public String getRequestFingerprint() {
        return requestFingerprint;
    }

    public String getResponseBody() {
        return responseBody;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}