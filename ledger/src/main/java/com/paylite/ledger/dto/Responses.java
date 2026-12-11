package com.paylite.ledger.dto;

import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.*;
import org.springframework.data.domain.Page;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class Responses {
    private Responses() {
    }

    public record AccountResponse(UUID id, UUID merchantId, String accountName, AccountType accountType,
                                  NormalBalance normalBalance, Currency currency, AccountStatus status,
                                  Instant createdAt) {
        public static AccountResponse from(Account a) {
            return new AccountResponse(a.getId(), a.getMerchantId(), a.getAccountName(), a.getAccountType(), a.getNormalBalance(), a.getCurrency(), a.getStatus(), a.getCreatedAt());
        }
    }

    public record EntryResponse(UUID accountId, String accountName, EntryType entryType, BigDecimal amount) {
    }

    public record LedgerResponse(UUID transactionId, String referenceId, TransactionType type, Currency currency,
                                 BigDecimal totalDebit, BigDecimal totalCredit, Instant createdAt,
                                 List<EntryResponse> entries, boolean idempotentReplay) {
    }

    public record BalanceResponse(UUID accountId, Currency currency, NormalBalance normalBalance, BigDecimal balance,
                                  Instant asOf) {
    }

    public record StatementEntryResponse(UUID entryId, UUID transactionId, TransactionType transactionType,
                                         String referenceId, EntryType entryType, BigDecimal amount, Currency currency,
                                         Instant createdAt) {
    }

    public record DailySummaryResponse(UUID merchantId, Currency currency, LocalDate date, BigDecimal totalCaptured,
                                       BigDecimal totalFees, BigDecimal totalRefunds, BigDecimal totalPayouts,
                                       BigDecimal net) {
    }

    public record TrialBalanceLine(Currency currency, BigDecimal totalDebits, BigDecimal totalCredits,
                                   boolean balanced) {
    }

    public record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {
        public static <T> PageResponse<T> of(Page<T> p) {
            return new PageResponse<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
        }
    }
}
