package com.paylite.payments.entity;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

// Stores the lifecycle and response of an idempotent operation.
@Entity
@Table(name = "idempotency_keys")
public class IdempotencyKey {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "merchant_id", nullable = false, updatable = false)
    private UUID merchantId;
    //incoming idempotency key
    @Column(name = "idempotency_key", nullable = false)
    private String key;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private IdempotencyOperation operation;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "payment_id", nullable = false)
    private Payment payment;//navigation property

    @Column(name = "request_fingerprint", length = 64)
    private String requestFingerprint;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private IdempotencyStatus status;

    @Column(name = "response_body", columnDefinition = "TEXT")
    private String responseBody;

    @Column(name = "http_status")
    private Integer httpStatus;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected IdempotencyKey() {
        // Required by JPA.
    }

    // Creates a pending operation before external processing.
    public IdempotencyKey(
            String key,
            IdempotencyOperation operation,
            Payment payment,
            String requestFingerprint,
            Instant createdAt
    ) {
        this.merchantId = payment.getMerchantId();
        this.key = key;
        this.operation = operation;
        this.payment = payment;
        this.requestFingerprint = requestFingerprint;
        this.createdAt = createdAt;
        this.status = IdempotencyStatus.PENDING;
    }

    // Preserves compatibility with existing completed operations.
    public IdempotencyKey(
            String key,
            IdempotencyOperation operation,
            Payment payment,
            String requestFingerprint,
            String responseBody,
            int httpStatus,
            Instant createdAt
    ) {
        this(
                key,
                operation,
                payment,
                requestFingerprint,
                createdAt
        );

        complete(responseBody, httpStatus);
    }

    // Completes an operation and stores its original response.
    public void complete(String responseBody, int httpStatus) {

        if (status != IdempotencyStatus.PENDING) {
            throw new IllegalStateException(
                    "Idempotent operation is already completed."
            );
        }

        if (responseBody == null || responseBody.isBlank()) {
            throw new IllegalArgumentException(
                    "Response body must not be empty."
            );
        }

        if (httpStatus < 100 || httpStatus > 599) {
            throw new IllegalArgumentException(
                    "Invalid HTTP status."
            );
        }

        this.responseBody = responseBody;
        this.httpStatus = httpStatus;
        this.status = IdempotencyStatus.COMPLETED;
    }

    public boolean isPending() {
        return status == IdempotencyStatus.PENDING;
    }

    public boolean isCompleted() {
        return status == IdempotencyStatus.COMPLETED;
    }

    public UUID getId() {
        return id;
    }

    public UUID getMerchantId() {
        return merchantId;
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

    public IdempotencyStatus getStatus() {
        return status;
    }

    public String getResponseBody() {
        return responseBody;
    }

    public Integer getHttpStatus() {
        return httpStatus;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}