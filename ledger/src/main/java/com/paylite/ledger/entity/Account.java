package com.paylite.ledger.entity;

import com.paylite.ledger.enums.AccountStatus;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.NormalBalance;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "accounts", uniqueConstraints = @UniqueConstraint(name = "uq_accounts_name_currency", columnNames = {"account_name", "currency"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Account {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @Column(name = "merchant_id")
    private UUID merchantId;
    @Column(name = "account_name", nullable = false)
    private String accountName;
    @Enumerated(EnumType.STRING)
    @Column(name = "account_type", nullable = false)
    private AccountType accountType;
    @Enumerated(EnumType.STRING)
    @Column(name = "normal_balance", nullable = false)
    private NormalBalance normalBalance;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 3)
    private Currency currency;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AccountStatus status;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public Account(UUID merchantId, String name, AccountType type, NormalBalance normal, Currency currency) {
        this.merchantId = merchantId;
        accountName = name;
        accountType = type;
        normalBalance = normal;
        this.currency = currency;
        status = AccountStatus.ACTIVE;
        createdAt = Instant.now();
    }
}
