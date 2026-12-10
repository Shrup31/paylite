package com.paylite.ledger.entity;

import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.TransactionStatus;
import com.paylite.ledger.enums.TransactionType;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "journal_transactions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class JournalTransaction {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @Enumerated(EnumType.STRING)
    @Column(name = "transaction_type", nullable = false, updatable = false)
    private TransactionType transactionType;
    @Column(name = "reference_id", nullable = false, updatable = false, unique = true)
    private String referenceId;
    @Column(updatable = false)
    private String description;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 3)
    private Currency currency;
    @Column(name = "total_debit", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal totalDebit;
    @Column(name = "total_credit", nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal totalCredit;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private TransactionStatus status;
    @Column(name = "reversal_of_id", updatable = false)
    private UUID reversalOfId;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public JournalTransaction(TransactionType t, String ref, String desc, Currency c, BigDecimal d, BigDecimal cr, UUID reversal) {
        transactionType = t;
        referenceId = ref;
        description = desc;
        currency = c;
        totalDebit = d;
        totalCredit = cr;
        status = TransactionStatus.POSTED;
        reversalOfId = reversal;
        createdAt = Instant.now();
    }
}
