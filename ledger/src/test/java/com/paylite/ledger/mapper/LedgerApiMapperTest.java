package com.paylite.ledger.mapper;

import com.paylite.ledger.dto.Responses;
import com.paylite.ledger.generated.model.*;

import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LedgerApiMapperTest {

    private static ValidatorFactory factory;
    private static LedgerApiMapper mapper;

    @BeforeAll
    static void setUp() {

        factory = Validation.buildDefaultValidatorFactory();

        mapper = new LedgerApiMapper(
                factory.getValidator()
        );
    }

    @AfterAll
    static void tearDown() {

        factory.close();
    }

    private CaptureRequest validCapture() {

        var request = new CaptureRequest();

        request.setMerchantId(UUID.randomUUID());
        request.setCurrency(Currency.INR);

        request.setAmount(new BigDecimal("1000.00"));
        request.setFee(new BigDecimal("20.00"));
        request.setNet(new BigDecimal("980.00"));

        request.setDescription("Payment capture");

        return request;
    }

    // TEST 1: Valid capture mapping

    @Test
    void shouldMapCaptureRequest() {

        var request = validCapture();

        var result = mapper.toInternal(request);

        assertEquals(
                request.getMerchantId(),
                result.merchantId()
        );

        assertEquals(
                com.paylite.ledger.enums.Currency.INR,
                result.currency()
        );

        assertEquals(
                new BigDecimal("1000.00"),
                result.amount()
        );

        assertEquals(
                new BigDecimal("20.00"),
                result.fee()
        );

        assertEquals(
                new BigDecimal("980.00"),
                result.net()
        );

        assertEquals(
                "Payment capture",
                result.description()
        );
    }

    // TEST 2: Reject invalid monetary precision

    @Test
    void shouldRejectInvalidPrecision() {

        var request = validCapture();

        request.setAmount(new BigDecimal("1000.001"));

        assertThrows(
                ConstraintViolationException.class,
                () -> mapper.toInternal(request)
        );
    }

    // TEST 3: Reject negative amount

    @Test
    void shouldRejectNegativeAmount() {

        var request = validCapture();

        request.setAmount(new BigDecimal("-100.00"));

        assertThrows(
                ConstraintViolationException.class,
                () -> mapper.toInternal(request)
        );
    }

    // TEST 4: Reject missing merchant ID

    @Test
    void shouldRejectMissingMerchantId() {

        var request = validCapture();

        request.setMerchantId(null);

        assertThrows(
                ConstraintViolationException.class,
                () -> mapper.toInternal(request)
        );
    }

    // TEST 5: Reject missing currency

    @Test
    void shouldRejectMissingCurrency() {

        var request = validCapture();

        request.setCurrency(null);

        assertThrows(
                ConstraintViolationException.class,
                () -> mapper.toInternal(request)
        );
    }

    // TEST 6: Reject blank reversal reason

    @Test
    void shouldRejectBlankReversalReason() {

        var request = new ReverseRequest();

        request.setReason("   ");

        assertThrows(
                ConstraintViolationException.class,
                () -> mapper.toInternal(request)
        );
    }

    // TEST 7: Map payout bank enum

    @Test
    void shouldMapPayoutBank() {

        var request = new PayoutRequest();

        request.setMerchantId(UUID.randomUUID());
        request.setCurrency(Currency.INR);
        request.setAmount(new BigDecimal("500.00"));
        request.setBank(BankName.HDFC);
        request.setDescription("Merchant payout");

        var result = mapper.toInternal(request);

        assertEquals(
                com.paylite.ledger.dto.Requests.BankName.HDFC,
                result.bank()
        );
    }

    // TEST 8: Map journal entry

    @Test
    void shouldMapEntryResponse() {

        UUID accountId = UUID.randomUUID();

        var entry = new Responses.EntryResponse(
                accountId,
                "Merchant Payable",
                com.paylite.ledger.enums.EntryType.CREDIT,
                new BigDecimal("980.00")
        );

        var result = mapper.toApiEntry(entry);

        assertEquals(accountId, result.getAccountId());

        assertEquals(
                "Merchant Payable",
                result.getAccountName()
        );

        assertEquals(
                EntryType.CREDIT,
                result.getEntryType()
        );

        assertEquals(
                new BigDecimal("980.00"),
                result.getAmount()
        );
    }

    // TEST 9: Ledger response and idempotency

    @Test
    void shouldMapLedgerResponse() {

        UUID transactionId = UUID.randomUUID();

        Instant createdAt =
                Instant.parse("2026-12-15T06:30:00Z");

        var internal = new Responses.LedgerResponse(
                transactionId,
                "capture-test-001",
                com.paylite.ledger.enums.TransactionType.CAPTURE,
                com.paylite.ledger.enums.Currency.INR,
                new BigDecimal("1000.00"),
                new BigDecimal("1000.00"),
                createdAt,
                List.of(),
                true
        );

        var result = mapper.toApi(internal);

        assertEquals(
                transactionId,
                result.getTransactionId()
        );

        assertEquals(
                "capture-test-001",
                result.getReferenceId()
        );

        assertEquals(
                TransactionType.CAPTURE,
                result.getType()
        );

        assertEquals(
                Currency.INR,
                result.getCurrency()
        );

        assertEquals(
                new BigDecimal("1000.00"),
                result.getTotalDebit()
        );

        assertEquals(
                new BigDecimal("1000.00"),
                result.getTotalCredit()
        );

        assertEquals(
                createdAt.atOffset(ZoneOffset.UTC),
                result.getCreatedAt()
        );

        assertTrue(result.getIdempotentReplay());
    }

    // TEST 10: Nullable merchant ID

    @Test
    void shouldPreserveNullMerchantId() {

        var internal = new Responses.AccountResponse(
                UUID.randomUUID(),
                null,
                "Platform Bank",
                com.paylite.ledger.enums.AccountType.PLATFORM_BANK,
                com.paylite.ledger.enums.NormalBalance.DEBIT,
                com.paylite.ledger.enums.Currency.INR,
                com.paylite.ledger.enums.AccountStatus.ACTIVE,
                Instant.now()
        );

        var result = mapper.toApi(internal);

        assertNull(result.getMerchantId());

        assertEquals(
                AccountType.PLATFORM_BANK,
                result.getAccountType()
        );
    }

    // TEST 11: Pagination metadata

    @Test
    void shouldMapAccountPagination() {

        var internal =
                new Responses.PageResponse<
                        Responses.AccountResponse>(
                        List.of(),
                        0,
                        20,
                        0L,
                        0
                );

        var result = mapper.toApiAccountPage(internal);

        assertEquals(0, result.getPage());
        assertEquals(20, result.getSize());
        assertEquals(0L, result.getTotalElements());
        assertEquals(0, result.getTotalPages());
        assertEquals(true, result.getFirst());
        assertEquals(true, result.getLast());

        var statement = mapper.toApiStatementPage(new Responses.PageResponse<>(List.of(), 4, 20, 25L, 2));
        assertEquals(false, statement.getFirst());
        assertEquals(true, statement.getLast());
        assertEquals(25L, statement.getTotalElements());

        assertTrue(result.getContent().isEmpty());
    }

    // TEST 12: Trial balance list

    @Test
    void shouldMapTrialBalanceList() {

        var internal = new Responses.TrialBalanceLine(
                com.paylite.ledger.enums.Currency.INR,
                new BigDecimal("1000.00"),
                new BigDecimal("1000.00"),
                true
        );

        var result = mapper.toApiTrialBalance(
                List.of(internal)
        );

        assertEquals(1, result.size());

        assertEquals(
                Currency.INR,
                result.get(0).getCurrency()
        );

        assertTrue(result.get(0).getBalanced());
    }
}