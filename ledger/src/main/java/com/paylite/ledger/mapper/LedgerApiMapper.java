package com.paylite.ledger.mapper;

import com.paylite.ledger.dto.Requests;
import com.paylite.ledger.dto.Responses;
import com.paylite.ledger.generated.model.*;

import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Component
public class LedgerApiMapper {

    private final Validator validator;

    public LedgerApiMapper(Validator validator) {
        this.validator = validator;
    }

    // ==========================================
    // 1. INTERNAL REQUEST VALIDATION
    // ==========================================

    private <T> T validate(T value) {

        var violations = validator.validate(value);

        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }

        return value;
    }

    // ==========================================
    // 2. ENUM CONVERSION
    // ==========================================

    private static <E extends Enum<E>> E mapEnum(
            Enum<?> source,
            Class<E> targetType) {

        return source == null
                ? null
                : Enum.valueOf(targetType, source.name());
    }

    // ==========================================
    // 3. DATE-TIME CONVERSION
    // ==========================================

    private static OffsetDateTime toOffsetDateTime(
            Instant instant) {

        return instant == null
                ? null
                : instant.atOffset(ZoneOffset.UTC);
    }

    // ==========================================
    // 4. CAPTURE REQUEST
    // Generated DTO -> Internal DTO
    // ==========================================

    private static BigDecimal normalizedMoney(BigDecimal value) {
        // Keep ordinary scale (e.g. 1000.00) for existing DTOs/tests.
        // Strip only surplus trailing zeros, never round actual excess precision.
        return value == null || value.scale() <= 2 ? value : value.stripTrailingZeros();
    }

    public Requests.CaptureRequest toInternal(
            CaptureRequest r) {

        return validate(new Requests.CaptureRequest(
                r.getMerchantId(),
                mapEnum(
                        r.getCurrency(),
                        com.paylite.ledger.enums.Currency.class
                ),
                normalizedMoney(r.getAmount()),
                normalizedMoney(r.getFee()),
                normalizedMoney(r.getNet()),
                r.getDescription()
        ));
    }

    // ==========================================
    // 5. REFUND REQUEST
    // ==========================================

    public Requests.RefundRequest toInternal(
            RefundRequest r) {

        return validate(new Requests.RefundRequest(
                r.getMerchantId(),
                mapEnum(
                        r.getCurrency(),
                        com.paylite.ledger.enums.Currency.class
                ),
                normalizedMoney(r.getAmount()),
                normalizedMoney(r.getFee()),
                normalizedMoney(r.getNet()),
                r.getDescription()
        ));
    }

    // ==========================================
    // 6. PAYOUT REQUEST
    // ==========================================

    public Requests.PayoutRequest toInternal(
            PayoutRequest r) {

        return validate(new Requests.PayoutRequest(
                r.getMerchantId(),
                mapEnum(
                        r.getCurrency(),
                        com.paylite.ledger.enums.Currency.class
                ),
                normalizedMoney(r.getAmount()),
                mapEnum(
                        r.getBank(),
                        Requests.BankName.class
                ),
                r.getDescription()
        ));
    }

    // ==========================================
    // 7. REVERSE REQUEST
    // ==========================================

    public Requests.ReverseRequest toInternal(
            ReverseRequest r) {

        return validate(new Requests.ReverseRequest(
                r.getReason()
        ));
    }

    // ==========================================
    // 8. CREATE ACCOUNT REQUEST
    // ==========================================

    public Requests.CreateAccountRequest toInternal(
            CreateAccountRequest r) {

        return validate(new Requests.CreateAccountRequest(
                r.getMerchantId(),
                mapEnum(
                        r.getCurrency(),
                        com.paylite.ledger.enums.Currency.class
                )
        ));
    }

    // ==========================================
    // 9. CURRENCY QUERY PARAMETER
    // Used by ReportController
    // ==========================================

    public com.paylite.ledger.enums.Currency toInternal(
            Currency currency) {

        return mapEnum(
                currency,
                com.paylite.ledger.enums.Currency.class
        );
    }

    // ==========================================
    // 10. ENTRY RESPONSE
    // Internal DTO -> Generated DTO
    // ==========================================

    public EntryResponse toApiEntry(
            Responses.EntryResponse r) {

        var result = new EntryResponse();

        result.setAccountId(r.accountId());
        result.setAccountName(r.accountName());

        result.setEntryType(
                mapEnum(r.entryType(), EntryType.class)
        );

        result.setAmount(r.amount());

        return result;
    }

    // ==========================================
    // 11. LEDGER RESPONSE
    // Capture, Refund, Payout, Reverse
    // ==========================================

    public LedgerResponse toApi(
            Responses.LedgerResponse r) {

        var result = new LedgerResponse();

        result.setTransactionId(r.transactionId());
        result.setReferenceId(r.referenceId());

        result.setType(
                mapEnum(r.type(), TransactionType.class)
        );

        result.setCurrency(
                mapEnum(r.currency(), Currency.class)
        );

        result.setTotalDebit(r.totalDebit());
        result.setTotalCredit(r.totalCredit());

        result.setCreatedAt(
                toOffsetDateTime(r.createdAt())
        );

        result.setEntries(
                r.entries()
                        .stream()
                        .map(this::toApiEntry)
                        .toList()
        );

        result.setIdempotentReplay(
                r.idempotentReplay()
        );

        return result;
    }

    // ==========================================
    // 12. ACCOUNT RESPONSE
    // ==========================================

    public AccountResponse toApi(
            Responses.AccountResponse r) {

        var result = new AccountResponse();

        result.setId(r.id());

        // May be null for platform-owned accounts.
        result.setMerchantId(r.merchantId());

        result.setAccountName(r.accountName());

        result.setAccountType(
                mapEnum(r.accountType(), AccountType.class)
        );

        result.setNormalBalance(
                mapEnum(r.normalBalance(), NormalBalance.class)
        );

        result.setCurrency(
                mapEnum(r.currency(), Currency.class)
        );

        result.setStatus(
                mapEnum(r.status(), AccountStatus.class)
        );

        result.setCreatedAt(
                toOffsetDateTime(r.createdAt())
        );

        return result;
    }

    // ==========================================
    // 13. BALANCE RESPONSE
    // ==========================================

    public BalanceResponse toApi(
            Responses.BalanceResponse r) {

        var result = new BalanceResponse();

        result.setAccountId(r.accountId());

        result.setCurrency(
                mapEnum(r.currency(), Currency.class)
        );

        result.setNormalBalance(
                mapEnum(r.normalBalance(), NormalBalance.class)
        );

        result.setBalance(r.balance());

        result.setAsOf(
                toOffsetDateTime(r.asOf())
        );

        return result;
    }

    // ==========================================
    // 14. STATEMENT ENTRY RESPONSE
    // ==========================================

    public StatementEntryResponse toApi(
            Responses.StatementEntryResponse r) {

        var result = new StatementEntryResponse();

        result.setEntryId(r.entryId());
        result.setTransactionId(r.transactionId());

        result.setTransactionType(
                mapEnum(
                        r.transactionType(),
                        TransactionType.class
                )
        );

        result.setReferenceId(r.referenceId());

        result.setEntryType(
                mapEnum(r.entryType(), EntryType.class)
        );

        result.setAmount(r.amount());

        result.setCurrency(
                mapEnum(r.currency(), Currency.class)
        );

        result.setCreatedAt(
                toOffsetDateTime(r.createdAt())
        );

        return result;
    }

    // ==========================================
    // 15. DAILY SUMMARY RESPONSE
    // ==========================================

    public DailySummaryResponse toApi(
            Responses.DailySummaryResponse r) {

        var result = new DailySummaryResponse();

        result.setMerchantId(r.merchantId());

        result.setCurrency(
                mapEnum(r.currency(), Currency.class)
        );

        result.setDate(r.date());
        result.setTotalCaptured(r.totalCaptured());
        result.setTotalFees(r.totalFees());
        result.setTotalRefunds(r.totalRefunds());
        result.setTotalPayouts(r.totalPayouts());
        result.setNet(r.net());

        return result;
    }

    // ==========================================
    // 16. TRIAL BALANCE LINE
    // ==========================================

    public TrialBalanceLine toApi(
            Responses.TrialBalanceLine r) {

        var result = new TrialBalanceLine();

        result.setCurrency(
                mapEnum(r.currency(), Currency.class)
        );

        result.setTotalDebits(r.totalDebits());
        result.setTotalCredits(r.totalCredits());
        result.setBalanced(r.balanced());

        return result;
    }

    // ==========================================
    // 17. TRIAL BALANCE LIST
    // ==========================================

    public List<TrialBalanceLine> toApiTrialBalance(
            List<Responses.TrialBalanceLine> records) {

        return records.stream()
                .map(this::toApi)
                .toList();
    }

    // ==========================================
    // 18. ACCOUNT PAGE RESPONSE
    // ==========================================

    public AccountPageResponse toApiAccountPage(
            Responses.PageResponse<Responses.AccountResponse> r) {

        var result = new AccountPageResponse();

        result.setContent(
                r.content()
                        .stream()
                        .map(this::toApi)
                        .toList()
        );

        result.setPage(r.page());
        result.setSize(r.size());
        result.setTotalElements(r.totalElements());
        result.setTotalPages(r.totalPages());
        result.setFirst(r.page() == 0);
        result.setLast(r.page() >= r.totalPages() - 1);

        return result;
    }

    // ==========================================
    // 19. STATEMENT PAGE RESPONSE
    // ==========================================

    public StatementPageResponse toApiStatementPage(
            Responses.PageResponse<
                    Responses.StatementEntryResponse> r) {

        var result = new StatementPageResponse();

        result.setContent(
                r.content()
                        .stream()
                        .map(this::toApi)
                        .toList()
        );

        result.setPage(r.page());
        result.setSize(r.size());
        result.setTotalElements(r.totalElements());
        result.setTotalPages(r.totalPages());
        result.setFirst(r.page() == 0);
        result.setLast(r.page() >= r.totalPages() - 1);

        return result;
    }
}