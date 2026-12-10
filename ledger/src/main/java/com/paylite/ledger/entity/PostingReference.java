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
    @Column(name = "transaction_id", nullable = false, updatable = false)
    private UUID transactionId;
    @Column(name = "reference_type", nullable = false, updatable = false)
    private String referenceType;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public PostingReference(String r, UUID tx, String type) {
        referenceId = r;
        transactionId = tx;
        referenceType = type;
        createdAt = Instant.now();
    }
}
