package com.paylite.ledger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paylite.ledger.entity.Account;
import com.paylite.ledger.entity.JournalEntry;
import com.paylite.ledger.entity.JournalTransaction;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.EntryType;
import com.paylite.ledger.enums.TransactionType;
import com.paylite.ledger.repository.AccountRepository;
import com.paylite.ledger.repository.JournalEntryRepository;
import com.paylite.ledger.repository.JournalTransactionRepository;
import com.paylite.ledger.repository.PostingReferenceRepository;
import com.paylite.ledger.service.AccountService;
import com.paylite.ledger.service.BalanceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:ledgeracceptance;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DEFAULT_NULL_ORDERING=HIGH;LOCK_TIMEOUT=20000;INIT=CREATE SCHEMA IF NOT EXISTS ledger")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestSecurityConfig.class)
class LedgerAcceptanceIT {
    @Value("${paylite.ledger.internal-token}")
    String internalToken;

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    AccountService accounts;
    @Autowired
    AccountRepository accountRepo;
    @Autowired
    JournalTransactionRepository txRepo;
    @Autowired
    JournalEntryRepository entryRepo;
    @Autowired
    PostingReferenceRepository refRepo;
    @Autowired
    BalanceService balances;
    @Autowired
    JdbcTemplate jdbc;

    private String admin() {
        return "Bearer " + TestJwt.token("PLATFORM_ADMIN", null, TestJwt.ADMIN_GRANTS, Duration.ofHours(1));
    }

    private String merchantToken(UUID merchantId) {
        return "Bearer " + TestJwt.token("MERCHANT_ADMIN", merchantId, List.of("LEDGER_READ"), Duration.ofHours(1));
    }

    @Test
    void done_when_c_unbalanced_posting_leaves_entries_transactions_and_balances_unchanged() throws Exception {
        UUID existingMerchant = UUID.randomUUID();
        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "seed-unbal-" + existingMerchant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":500.00,"fee":10.00,"net":490.00}
                                """.formatted(existingMerchant)))
                .andExpect(status().isCreated());

        Account clearing = accounts.platformAccount(AccountType.CUSTOMER_CLEARING, Currency.INR);
        Account feeIncome = accounts.platformAccount(AccountType.PLATFORM_FEE_INCOME, Currency.INR);
        Account merchantAcc = accounts.merchantAccount(existingMerchant, Currency.INR);

        long txCountBefore = txRepo.count();
        long entryCountBefore = entryRepo.count();
        long refCountBefore = refRepo.count();
        long accountCountBefore = accountRepo.count();
        BigDecimal clearingBefore = balances.compute(clearing);
        BigDecimal feeBefore = balances.compute(feeIncome);
        BigDecimal merchantBefore = balances.compute(merchantAcc);

        // Unbalanced capture for existing merchant
        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "bad-existing-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":1000.00,"fee":20.00,"net":970.00}
                                """.formatted(existingMerchant)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("UNBALANCED_TRANSACTION"));

        // Unbalanced capture for brand new merchant (also creates no orphan account)
        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "bad-new-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":1000.00,"fee":20.00,"net":970.00}
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("UNBALANCED_TRANSACTION"));

        assertThat(txRepo.count()).isEqualTo(txCountBefore);
        assertThat(entryRepo.count()).isEqualTo(entryCountBefore);
        assertThat(refRepo.count()).isEqualTo(refCountBefore);
        assertThat(accountRepo.count()).isEqualTo(accountCountBefore);
        assertThat(balances.compute(clearing)).isEqualByComparingTo(clearingBefore);
        assertThat(balances.compute(feeIncome)).isEqualByComparingTo(feeBefore);
        assertThat(balances.compute(merchantAcc)).isEqualByComparingTo(merchantBefore);
    }

    @Test
    void done_when_d_capture_and_reverse_restores_balances_and_preserves_original_entries() throws Exception {
        UUID merchant = UUID.randomUUID();
        Account clearing = accounts.platformAccount(AccountType.CUSTOMER_CLEARING, Currency.INR);
        Account feeIncome = accounts.platformAccount(AccountType.PLATFORM_FEE_INCOME, Currency.INR);
        BigDecimal clearingStart = balances.compute(clearing);
        BigDecimal feeStart = balances.compute(feeIncome);

        MvcResult captureRes = mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "rev-cap-" + merchant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":1000.00,"fee":20.00,"net":980.00,"description":"To reverse"}
                                """.formatted(merchant)))
                .andExpect(status().isCreated())
                .andReturn();

        UUID originalTxId = UUID.fromString(mapper.readTree(captureRes.getResponse().getContentAsString()).get("transactionId").asText());
        Account merchantAcc = accounts.merchantAccount(merchant, Currency.INR);

        assertThat(balances.compute(merchantAcc)).isEqualByComparingTo("980.00");
        assertThat(balances.compute(clearing).subtract(clearingStart)).isEqualByComparingTo("1000.00");
        assertThat(balances.compute(feeIncome).subtract(feeStart)).isEqualByComparingTo("20.00");

        List<JournalEntry> originalEntriesSnapshot = entryRepo.findByTransaction_Id(originalTxId);
        assertThat(originalEntriesSnapshot).hasSize(3);
        Map<UUID, String> originalSnapshotById = originalEntriesSnapshot.stream().collect(Collectors.toMap(
                JournalEntry::getId,
                e -> e.getAccount().getId() + ":" + e.getEntryType() + ":" + e.getAmount().setScale(2)
        ));

        String reverseKey = "rev-key-" + merchant;
        MvcResult reversalRes = mvc.perform(post("/api/v1/ledger/transactions/{id}/reverse", originalTxId)
                        .header("Authorization", admin())
                        .header("Idempotency-Key", reverseKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Customer chargeback\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("REVERSAL"))
                .andExpect(jsonPath("$.entries.length()").value(3))
                .andExpect(jsonPath("$.idempotentReplay").value(false))
                .andReturn();

        UUID reversalTxId = UUID.fromString(mapper.readTree(reversalRes.getResponse().getContentAsString()).get("transactionId").asText());

        // Every affected account returns to its starting balance
        assertThat(balances.compute(merchantAcc)).isEqualByComparingTo("0.00");
        assertThat(balances.compute(clearing)).isEqualByComparingTo(clearingStart);
        assertThat(balances.compute(feeIncome)).isEqualByComparingTo(feeStart);

        // Original entries retain their IDs and values
        List<JournalEntry> originalEntriesAfter = entryRepo.findByTransaction_Id(originalTxId);
        assertThat(originalEntriesAfter).hasSize(3);
        Map<UUID, String> afterById = originalEntriesAfter.stream().collect(Collectors.toMap(
                JournalEntry::getId,
                e -> e.getAccount().getId() + ":" + e.getEntryType() + ":" + e.getAmount().setScale(2)
        ));
        assertThat(afterById).isEqualTo(originalSnapshotById);

        // New linked transaction contains opposite entries
        JournalTransaction reversalTx = txRepo.findById(reversalTxId).orElseThrow();
        assertThat(reversalTx.getReversalOfId()).isEqualTo(originalTxId);
        assertThat(reversalTx.getTransactionType()).isEqualTo(TransactionType.REVERSAL);

        List<JournalEntry> reversalEntries = entryRepo.findByTransaction_Id(reversalTxId);
        assertThat(reversalEntries).hasSize(3);
        Map<UUID, EntryType> expectedOppositeByAccount = originalEntriesSnapshot.stream().collect(Collectors.toMap(
                e -> e.getAccount().getId(),
                e -> e.getEntryType() == EntryType.DEBIT ? EntryType.CREDIT : EntryType.DEBIT
        ));
        for (JournalEntry revEntry : reversalEntries) {
            assertThat(revEntry.getEntryType()).isEqualTo(expectedOppositeByAccount.get(revEntry.getAccount().getId()));
        }

        // Cannot reverse the same transaction twice (new key -> 409 ALREADY_REVERSED)
        mvc.perform(post("/api/v1/ledger/transactions/{id}/reverse", originalTxId)
                        .header("Authorization", admin())
                        .header("Idempotency-Key", "rev-twice-" + merchant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Second attempt\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_REVERSED"));

        // Cannot reverse a reversal transaction itself
        mvc.perform(post("/api/v1/ledger/transactions/{id}/reverse", reversalTxId)
                        .header("Authorization", admin())
                        .header("Idempotency-Key", "rev-of-rev-" + merchant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Reverse the reversal\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_REVERSED"));

        // Replaying the original reversal key returns the reversal transaction idempotently
        mvc.perform(post("/api/v1/ledger/transactions/{id}/reverse", originalTxId)
                        .header("Authorization", admin())
                        .header("Idempotency-Key", reverseKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Customer chargeback\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transactionId").value(reversalTxId.toString()))
                .andExpect(jsonPath("$.idempotentReplay").value(true));
    }

    @Test
    void done_when_e_daily_summary_matches_hand_calculated_values_and_excludes_other_merchant_and_adjacent_date() throws Exception {
        UUID merchantA = UUID.randomUUID();
        UUID merchantB = UUID.randomUUID();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        // Today for Merchant A: capture 1000 (fee 20, net 980) + refund 200 (fee 0, net 200)
        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "ds-cap-a-" + merchantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":1000.00,"fee":20.00,"net":980.00}
                                """.formatted(merchantA)))
                .andExpect(status().isCreated());

        mvc.perform(post("/api/v1/ledger/refund")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "ds-ref-a-" + merchantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":200.00,"fee":0.00,"net":200.00}
                                """.formatted(merchantA)))
                .andExpect(status().isCreated());

        // Different merchant B on same UTC date (must be excluded)
        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "ds-cap-b-" + merchantB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":500.00,"fee":10.00,"net":490.00}
                                """.formatted(merchantB)))
                .andExpect(status().isCreated());

        // Adjacent UTC date (yesterday) for Merchant A (must be excluded from today's summary)
        MvcResult yesterdayRes = mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "ds-cap-a-yest-" + merchantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":300.00,"fee":6.00,"net":294.00}
                                """.formatted(merchantA)))
                .andExpect(status().isCreated())
                .andReturn();
        UUID yesterdayTxId = UUID.fromString(mapper.readTree(yesterdayRes.getResponse().getContentAsString()).get("transactionId").asText());
        Instant yesterdayInstant = today.minusDays(1).atTime(23, 59, 59).toInstant(ZoneOffset.UTC);
        jdbc.update("UPDATE ledger.journal_transactions SET created_at = ? WHERE id = ?", Timestamp.from(yesterdayInstant), yesterdayTxId);
        jdbc.update("UPDATE ledger.journal_entries SET created_at = ? WHERE transaction_id = ?", Timestamp.from(yesterdayInstant), yesterdayTxId);

        mvc.perform(get("/api/v1/ledger/reports/daily-summary")
                        .header("Authorization", merchantToken(merchantA))
                        .param("merchantId", merchantA.toString())
                        .param("currency", "INR")
                        .param("date", today.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.merchantId").value(merchantA.toString()))
                .andExpect(jsonPath("$.currency").value("INR"))
                .andExpect(jsonPath("$.date").value(today.toString()))
                .andExpect(jsonPath("$.totalCaptured").value(1000.0))
                .andExpect(jsonPath("$.totalFees").value(20.0))
                .andExpect(jsonPath("$.totalRefunds").value(200.0))
                .andExpect(jsonPath("$.totalPayouts").value(0.0))
                .andExpect(jsonPath("$.net").value(780.0));

        // Verify yesterday's summary sees only yesterday's 300.00 capture
        mvc.perform(get("/api/v1/ledger/reports/daily-summary")
                        .header("Authorization", merchantToken(merchantA))
                        .param("merchantId", merchantA.toString())
                        .param("currency", "INR")
                        .param("date", today.minusDays(1).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCaptured").value(300.0))
                .andExpect(jsonPath("$.totalFees").value(6.0))
                .andExpect(jsonPath("$.totalRefunds").value(0.0))
                .andExpect(jsonPath("$.net").value(294.0));

        // Also add a payout and a reversal today for Merchant A to confirm payouts & reversal net impact
        MvcResult secondCap = mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "ds-cap2-a-" + merchantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":400.00,"fee":8.00,"net":392.00}
                                """.formatted(merchantA)))
                .andExpect(status().isCreated())
                .andReturn();
        UUID secondCapId = UUID.fromString(mapper.readTree(secondCap.getResponse().getContentAsString()).get("transactionId").asText());

        mvc.perform(post("/api/v1/ledger/transactions/{id}/reverse", secondCapId)
                        .header("Authorization", admin())
                        .header("Idempotency-Key", "ds-rev2-a-" + merchantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Reversal reconciliation check\"}"))
                .andExpect(status().isCreated());

        mvc.perform(post("/api/v1/ledger/payouts")
                        .header("Authorization", admin())
                        .header("Idempotency-Key", "ds-pay-a-" + merchantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":100.00,"bank":"HDFC"}
                                """.formatted(merchantA)))
                .andExpect(status().isCreated());

        // Captured = 1000 + 400 = 1400; Fees = 20 + 8 = 28; Refunds = 200; Payouts = 100;
        // Net = 980 - 200 + 392 - 392 - 100 = 680.00
        mvc.perform(get("/api/v1/ledger/reports/daily-summary")
                        .header("Authorization", merchantToken(merchantA))
                        .param("merchantId", merchantA.toString())
                        .param("currency", "INR")
                        .param("date", today.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCaptured").value(1400.0))
                .andExpect(jsonPath("$.totalFees").value(28.0))
                .andExpect(jsonPath("$.totalRefunds").value(200.0))
                .andExpect(jsonPath("$.totalPayouts").value(100.0))
                .andExpect(jsonPath("$.net").value(680.0));
    }

    @Test
    void inr_and_usd_are_tracked_separately_and_required_tables_and_decimal_columns_exist() throws Exception {
        UUID merchant = UUID.randomUUID();
        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "inr-sep-" + merchant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":250.00,"fee":5.00,"net":245.00}
                                """.formatted(merchant)))
                .andExpect(status().isCreated());

        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "usd-sep-" + merchant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"USD","amount":100.00,"fee":3.00,"net":97.00}
                                """.formatted(merchant)))
                .andExpect(status().isCreated());

        Account inrAcc = accounts.merchantAccount(merchant, Currency.INR);
        Account usdAcc = accounts.merchantAccount(merchant, Currency.USD);
        assertThat(inrAcc.getId()).isNotEqualTo(usdAcc.getId());
        assertThat(balances.compute(inrAcc)).isEqualByComparingTo("245.00");
        assertThat(balances.compute(usdAcc)).isEqualByComparingTo("97.00");

        MvcResult tb = mvc.perform(get("/api/v1/ledger/reports/trial-balance").header("Authorization", admin()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode lines = mapper.readTree(tb.getResponse().getContentAsString());
        assertThat(lines).hasSize(2);
        assertThat(lines).allSatisfy(line -> assertThat(line.get("balanced").asBoolean()).isTrue());

        List<String> tables = jdbc.queryForList(
                "SELECT LOWER(table_name) FROM information_schema.tables WHERE LOWER(table_schema) = 'ledger'",
                String.class);
        assertThat(tables).contains("accounts", "journal_transactions", "journal_entries", "posting_references");

        Integer precision = jdbc.queryForObject(
                "SELECT numeric_precision FROM information_schema.columns WHERE LOWER(table_schema) = 'ledger' AND LOWER(table_name) = 'journal_entries' AND LOWER(column_name) = 'amount'",
                Integer.class);
        Integer scale = jdbc.queryForObject(
                "SELECT numeric_scale FROM information_schema.columns WHERE LOWER(table_schema) = 'ledger' AND LOWER(table_name) = 'journal_entries' AND LOWER(column_name) = 'amount'",
                Integer.class);
        assertThat(precision).isEqualTo(19);
        assertThat(scale).isEqualTo(4);
    }
}
