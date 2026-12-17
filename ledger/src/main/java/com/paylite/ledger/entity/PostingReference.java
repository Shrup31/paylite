package com.paylite.ledger.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "posting_references")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PostingReference {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @Column(name = "reference_id", nullable = false, updatable = false, unique = true)
    private String referenceId;
    @Column(name = "transaction_id", updatable = false)
    private UUID transactionId;

    @Column(name = "failure_code", length = 32, updatable = false)
    private String failureCode;

    public static PostingReference rejectedRefund(String ref, String fingerprint) {
        var rejected = new PostingReference(ref, null, "REFUND", fingerprint);
        rejected.failureCode = "INSUFFICIENT_BALANCE";
        return rejected;
    }
    @Column(name = "reference_type", nullable = false, updatable = false)
    private String referenceType;
    @Column(name = "request_fingerprint", length = 64, updatable = false)
    private String requestFingerprint;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public PostingReference(String r, UUID tx, String type, String fingerprint) {
        if (fingerprint == null || !fingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("New postings require a SHA-256 request fingerprint");
        }
        requestFingerprint = fingerprint;
        referenceId = r;
        transactionId = tx;
        referenceType = type;
        createdAt = Instant.now();
    }
}
