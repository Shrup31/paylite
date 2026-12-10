package com.paylite.ledger.entity;

import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.EntryType;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "journal_entries")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class JournalEntry {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false, updatable = false)
    private JournalTransaction transaction;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "account_id", nullable = false, updatable = false)
    private Account account;
    @Enumerated(EnumType.STRING)
    @Column(name = "entry_type", nullable = false, updatable = false)
    private EntryType entryType;
    @Column(nullable = false, updatable = false, precision = 19, scale = 4)
    private BigDecimal amount;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 3)
    private Currency currency;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public JournalEntry(JournalTransaction tx, Account a, EntryType t, BigDecimal amount) {
        transaction = tx;
        account = a;
        entryType = t;
        this.amount = amount;
        currency = a.getCurrency();
        createdAt = Instant.now();
    }
}
