package com.paylite.ledger;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paylite.ledger.dto.Requests.BankName;
import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.repository.AccountRepository;
import com.paylite.ledger.service.AccountService;
import com.paylite.ledger.service.BalanceService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.security.interfaces.RSAPublicKey;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestSecurityConfig.class)
@ExtendWith(OutputCaptureExtension.class)
class LedgerApiIT {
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
    BalanceService balances;
    @Autowired
    JdbcTemplate jdbc;

    private String admin() {
        return "Bearer " + TestJwt.token("PLATFORM_ADMIN", null, TestJwt.ADMIN_GRANTS, Duration.ofHours(1));
    }

    private String merchantToken(UUID merchantId, List<String> permissions) {
        return "Bearer " + TestJwt.token("MERCHANT_ADMIN", merchantId, permissions, Duration.ofHours(1));
    }

    @Test
    void capture_then_replay_is_idempotent_and_conflict_on_reuse() throws Exception {
        UUID merchant = UUID.randomUUID();
        String key = "cap-" + merchant;
        String body = """
                {"merchantId":"%s","currency":"INR","amount":1000.00,"fee":20.00,"net":980.00,"description":"Order 1"}
                """.formatted(merchant);

        MvcResult created = mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.transactionId").isNotEmpty())
                .andExpect(jsonPath("$.type").value("CAPTURE"))
                .andExpect(jsonPath("$.currency").value("INR"))
                .andExpect(jsonPath("$.totalDebit").value(1000.0))
                .andExpect(jsonPath("$.totalCredit").value(1000.0))
                .andExpect(jsonPath("$.createdAt", endsWith("Z")))
                .andExpect(jsonPath("$.entries.length()").value(3))
                .andExpect(jsonPath("$.idempotentReplay").value(false))
                .andReturn();

        JsonNode createdJson = mapper.readTree(created.getResponse().getContentAsString());
        String txId = createdJson.get("transactionId").asText();
        assertThat(UUID.fromString(txId)).isNotNull();

        MvcResult replayed = mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transactionId").value(txId))
                .andExpect(jsonPath("$.idempotentReplay").value(true))
                .andReturn();

        JsonNode replayJson = mapper.readTree(replayed.getResponse().getContentAsString());
        assertThat(replayJson.get("totalDebit").decimalValue()).isEqualByComparingTo("1000.00");
        assertThat(replayJson.get("totalCredit").decimalValue()).isEqualByComparingTo("1000.00");

        String modifiedBody = """
                {"merchantId":"%s","currency":"INR","amount":1001.00,"fee":21.00,"net":980.00,"description":"Order 1"}
                """.formatted(merchant);
        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(modifiedBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
    }

    @Test
    void unbalanced_capture_returns_problem_details() throws Exception {
        String body = """
                {"merchantId":"%s","currency":"INR","amount":1000.00,"fee":20.00,"net":970.00}
                """.formatted(UUID.randomUUID());
        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "bad-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("UNBALANCED_TRANSACTION"));
    }

    @Test
    void refund_posts_entries_updates_balances_and_replays_idempotently() throws Exception {
        UUID merchant = UUID.randomUUID();

        Account clearing = accounts.platformAccount(AccountType.CUSTOMER_CLEARING, Currency.INR);
        Account feeIncome = accounts.platformAccount(AccountType.PLATFORM_FEE_INCOME, Currency.INR);
        BigDecimal clearingBefore = balances.compute(clearing);
        BigDecimal feeBefore = balances.compute(feeIncome);

        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "capture:" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":1000.00,"fee":20.00,"net":980.00,"description":"Cap"}
                                """.formatted(merchant)))
                .andExpect(status().isCreated());

        Account merchantAcc = accounts.merchantAccount(merchant, Currency.INR);
        String refundKey = "refund:" + UUID.randomUUID();
        String refundBody = """
                {"merchantId":"%s","currency":"INR","amount":200.00,"fee":0.00,"net":200.00,"description":"Partial refund"}
                """.formatted(merchant);

        MvcResult refundRes = mvc.perform(post("/api/v1/ledger/refund")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", refundKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(refundBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("REFUND"))
                .andExpect(jsonPath("$.totalDebit").value(200.0))
                .andExpect(jsonPath("$.totalCredit").value(200.0))
                .andExpect(jsonPath("$.entries.length()").value(2))
                .andExpect(jsonPath("$.idempotentReplay").value(false))
                .andReturn();

        JsonNode refundJson = mapper.readTree(refundRes.getResponse().getContentAsString());
        String refundTxId = refundJson.get("transactionId").asText();
        assertThat(refundJson.get("entries")).anySatisfy(e -> {
            assertThat(e.get("accountId").asText()).isEqualTo(merchantAcc.getId().toString());
            assertThat(e.get("entryType").asText()).isEqualTo("DEBIT");
            assertThat(e.get("amount").decimalValue()).isEqualByComparingTo("200.00");
        });
        assertThat(refundJson.get("entries")).anySatisfy(e -> {
            assertThat(e.get("accountId").asText()).isEqualTo(clearing.getId().toString());
            assertThat(e.get("entryType").asText()).isEqualTo("CREDIT");
            assertThat(e.get("amount").decimalValue()).isEqualByComparingTo("200.00");
        });

        assertThat(balances.compute(merchantAcc)).isEqualByComparingTo("780.00");
        assertThat(balances.compute(feeIncome).subtract(feeBefore)).isEqualByComparingTo("20.00");
        assertThat(balances.compute(clearing).subtract(clearingBefore)).isEqualByComparingTo("800.00");

        // Replay refund
        mvc.perform(post("/api/v1/ledger/refund")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", refundKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(refundBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transactionId").value(refundTxId))
                .andExpect(jsonPath("$.idempotentReplay").value(true));

        assertThat(balances.compute(merchantAcc)).isEqualByComparingTo("780.00");
        assertThat(balances.compute(feeIncome).subtract(feeBefore)).isEqualByComparingTo("20.00");
        assertThat(balances.compute(clearing).subtract(clearingBefore)).isEqualByComparingTo("800.00");

        // Overdraw refund rejected
        mvc.perform(post("/api/v1/ledger/refund")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "refund:" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":800.00,"fee":0.00,"net":800.00,"description":"Too big"}
                                """.formatted(merchant)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_BALANCE"));
    }

    @Test
    void admin_payout_posts_entries_updates_balances_and_replays_idempotently() throws Exception {
        UUID merchant = UUID.randomUUID();
        Account hdfc = accounts.bankAccount(BankName.HDFC, Currency.INR);
        Account sbi = accounts.bankAccount(BankName.SBI, Currency.INR);
        BigDecimal hdfcBefore = balances.compute(hdfc);
        BigDecimal sbiBefore = balances.compute(sbi);

        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "cap-pay-" + merchant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":1000.00,"fee":20.00,"net":980.00}
                                """.formatted(merchant)))
                .andExpect(status().isCreated());

        Account merchantAcc = accounts.merchantAccount(merchant, Currency.INR);
        String payoutKey = "payout-hdfc-" + merchant;
        String payoutBody = """
                {"merchantId":"%s","currency":"INR","amount":300.00,"bank":"HDFC","description":"Weekly settlement"}
                """.formatted(merchant);

        MvcResult payoutRes = mvc.perform(post("/api/v1/ledger/payouts")
                        .header("Authorization", admin())
                        .header("Idempotency-Key", payoutKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payoutBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("PAYOUT"))
                .andExpect(jsonPath("$.entries.length()").value(2))
                .andExpect(jsonPath("$.idempotentReplay").value(false))
                .andReturn();

        JsonNode payoutJson = mapper.readTree(payoutRes.getResponse().getContentAsString());
        String payoutTxId = payoutJson.get("transactionId").asText();
        assertThat(payoutJson.get("entries")).anySatisfy(e -> {
            assertThat(e.get("accountId").asText()).isEqualTo(merchantAcc.getId().toString());
            assertThat(e.get("entryType").asText()).isEqualTo("DEBIT");
            assertThat(e.get("amount").decimalValue()).isEqualByComparingTo("300.00");
        });
        assertThat(payoutJson.get("entries")).anySatisfy(e -> {
            assertThat(e.get("accountId").asText()).isEqualTo(hdfc.getId().toString());
            assertThat(e.get("entryType").asText()).isEqualTo("CREDIT");
            assertThat(e.get("amount").decimalValue()).isEqualByComparingTo("300.00");
        });

        assertThat(balances.compute(merchantAcc)).isEqualByComparingTo("680.00");
        assertThat(balances.compute(hdfc).subtract(hdfcBefore)).isEqualByComparingTo("-300.00");

        // Replay payout
        mvc.perform(post("/api/v1/ledger/payouts")
                        .header("Authorization", admin())
                        .header("Idempotency-Key", payoutKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payoutBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transactionId").value(payoutTxId))
                .andExpect(jsonPath("$.idempotentReplay").value(true));

        assertThat(balances.compute(merchantAcc)).isEqualByComparingTo("680.00");
        assertThat(balances.compute(hdfc).subtract(hdfcBefore)).isEqualByComparingTo("-300.00");

        // SBI payout also works
        mvc.perform(post("/api/v1/ledger/payouts")
                        .header("Authorization", admin())
                        .header("Idempotency-Key", "payout-sbi-" + merchant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":180.00,"bank":"SBI","description":"SBI settlement"}
                                """.formatted(merchant)))
                .andExpect(status().isCreated());
        assertThat(balances.compute(merchantAcc)).isEqualByComparingTo("500.00");
        assertThat(balances.compute(sbi).subtract(sbiBefore)).isEqualByComparingTo("-180.00");
    }

    @Test
    void statements_support_pagination_sorting_and_date_filtering() throws Exception {
        UUID merchant = UUID.randomUUID();
        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "stmt-1-" + merchant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":300.00,"fee":0.00,"net":300.00}
                                """.formatted(merchant)))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "stmt-2-" + merchant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":100.00,"fee":0.00,"net":100.00}
                                """.formatted(merchant)))
                .andExpect(status().isCreated());
        MvcResult olderRes = mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "stmt-3-" + merchant)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":500.00,"fee":0.00,"net":500.00}
                                """.formatted(merchant)))
                .andExpect(status().isCreated())
                .andReturn();

        UUID olderTxId = UUID.fromString(mapper.readTree(olderRes.getResponse().getContentAsString()).get("transactionId").asText());
        Instant yesterday = LocalDate.now(ZoneOffset.UTC).minusDays(2).atTime(12, 0).toInstant(ZoneOffset.UTC);
        jdbc.update("UPDATE ledger.journal_entries SET created_at = ? WHERE transaction_id = ?", Timestamp.from(yesterday), olderTxId);

        Account acc = accounts.merchantAccount(merchant, Currency.INR);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        mvc.perform(get("/api/v1/ledger/accounts/{id}/statement", acc.getId())
                        .header("Authorization", admin()).param("page", "2147483647"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(3)).andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.first").value(false)).andExpect(jsonPath("$.last").value(true));

        mvc.perform(get("/api/v1/ledger/accounts/{id}/statement", acc.getId())
                        .header("Authorization", merchantToken(merchant, List.of("LEDGER_READ")))
                        .param("from", today.toString())
                        .param("to", today.toString())
                        .param("page", "0")
                        .param("size", "1")
                        .param("sort", "amount,asc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.first").value(true))
                .andExpect(jsonPath("$.last").value(false))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].amount").value(100.0));

        mvc.perform(get("/api/v1/ledger/accounts/{id}/statement", acc.getId())
                        .header("Authorization", merchantToken(merchant, List.of("LEDGER_READ")))
                        .param("from", today.toString())
                        .param("to", today.minusDays(1).toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));

        mvc.perform(get("/api/v1/ledger/accounts/{id}/statement", acc.getId())
                        .header("Authorization", merchantToken(merchant, List.of("LEDGER_READ")))
                        .param("sort", "nonExistentField,asc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_SORT"));
    }

    @Test
    void authorization_enforces_merchant_isolation_and_admin_roles() throws Exception {
        UUID merchantA = UUID.randomUUID();
        UUID merchantB = UUID.randomUUID();

        MvcResult capB = mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "auth-b-" + merchantB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":500.00,"fee":10.00,"net":490.00}
                                """.formatted(merchantB)))
                .andExpect(status().isCreated())
                .andReturn();
        String txB = mapper.readTree(capB.getResponse().getContentAsString()).get("transactionId").asText();

        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "auth-a-" + merchantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":400.00,"fee":8.00,"net":392.00}
                                """.formatted(merchantA)))
                .andExpect(status().isCreated());

        Account accA = accounts.merchantAccount(merchantA, Currency.INR);
        Account accB = accounts.merchantAccount(merchantB, Currency.INR);
        String tokenA = merchantToken(merchantA, List.of("LEDGER_READ"));

        // Missing / invalid / expired tokens -> 401
        mvc.perform(get("/api/v1/ledger/accounts/" + accA.getId() + "/balance"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mvc.perform(get("/api/v1/ledger/accounts/" + accA.getId() + "/balance")
                        .header("Authorization", "Bearer not.a.jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        String expired = "Bearer " + TestJwt.token("MERCHANT_ADMIN", merchantA, List.of(), Duration.ofSeconds(-30));
        mvc.perform(get("/api/v1/ledger/accounts/" + accA.getId() + "/balance")
                        .header("Authorization", expired))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        // Merchant A accessing own endpoints -> 200
        mvc.perform(get("/api/v1/ledger/accounts").header("Authorization", tokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/v1/ledger/accounts/{id}", accA.getId()).header("Authorization", tokenA))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/ledger/accounts/{id}/balance", accA.getId()).header("Authorization", tokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(392.0));
        mvc.perform(get("/api/v1/ledger/accounts/{id}/statement", accA.getId()).header("Authorization", tokenA))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/ledger/reports/daily-summary")
                        .header("Authorization", tokenA)
                        .param("merchantId", merchantA.toString())
                        .param("currency", "INR")
                        .param("date", LocalDate.now(ZoneOffset.UTC).toString()))
                .andExpect(status().isOk());

        // Merchant A denied access to Merchant B's resources -> 403
        mvc.perform(get("/api/v1/ledger/accounts/{id}", accB.getId()).header("Authorization", tokenA))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/api/v1/ledger/accounts/{id}/balance", accB.getId()).header("Authorization", tokenA))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/api/v1/ledger/accounts/{id}/statement", accB.getId()).header("Authorization", tokenA))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/api/v1/ledger/reports/daily-summary")
                        .header("Authorization", tokenA)
                        .param("merchantId", merchantB.toString())
                        .param("currency", "INR")
                        .param("date", LocalDate.now(ZoneOffset.UTC).toString()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // Merchant A denied payout, trial balance, reversal, with 403 and direct posting with 401
        mvc.perform(post("/api/v1/ledger/payouts")
                        .header("Authorization", merchantToken(merchantA, List.of("LEDGER_READ")))
                        .header("Idempotency-Key", "denied-payout-" + merchantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":10.00,"bank":"HDFC"}
                                """.formatted(merchantA)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mvc.perform(get("/api/v1/ledger/reports/trial-balance").header("Authorization", tokenA))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mvc.perform(post("/api/v1/ledger/transactions/{id}/reverse", txB)
                        .header("Authorization", merchantToken(merchantB, List.of("LEDGER_READ")))
                        .header("Idempotency-Key", "denied-rev-" + merchantB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"nope\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mvc.perform(post("/api/v1/ledger/capture")
                        .header("Authorization", tokenA)
                        .header("Idempotency-Key", "denied-cap-" + merchantA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":10.00,"fee":0.00,"net":10.00}
                                """.formatted(merchantA)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        // A merchant role requires a non-null canonical merchant UUID.
        String noMerchantToken = merchantToken(null, List.of("LEDGER_READ"));
        mvc.perform(get("/api/v1/ledger/accounts").header("Authorization", noMerchantToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        mvc.perform(get("/api/v1/ledger/accounts").header("Authorization", merchantToken(merchantA, List.of())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mvc.perform(get("/api/v1/ledger/accounts").header("Authorization", merchantToken(merchantA, List.of("LEDGER_POST"))))
                .andExpect(status().isUnauthorized());

        // Platform admin succeeds across all accounts and trial balance
        mvc.perform(get("/api/v1/ledger/accounts/{id}/balance", accB.getId()).header("Authorization", admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(490.0));
        mvc.perform(get("/api/v1/ledger/reports/daily-summary")
                        .header("Authorization", admin())
                        .param("merchantId", merchantB.toString())
                        .param("currency", "INR")
                        .param("date", LocalDate.now(ZoneOffset.UTC).toString()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/ledger/reports/trial-balance").header("Authorization", admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void validation_and_missing_idempotency_key_return_problem_details() throws Exception {
        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":100.00,"fee":0.00,"net":100.00}
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MISSING_HEADER"));

        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "   ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":100.00,"fee":0.00,"net":100.00}
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "neg-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"merchantId":"%s","currency":"INR","amount":-10.00,"fee":0.00,"net":-10.00}
                                """.formatted(UUID.randomUUID())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void correlation_id_is_preserved_or_generated_and_logged_without_secrets(CapturedOutput output) throws Exception {
        String token = TestJwt.token("PLATFORM_ADMIN", null, TestJwt.ADMIN_GRANTS, Duration.ofHours(1));
        String bearer = "Bearer " + token;

        mvc.perform(get("/api/v1/ledger/reports/trial-balance")
                        .header("Authorization", bearer)
                        .header("X-Correlation-Id", "corr-check-987"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Correlation-Id", "corr-check-987"));

        MvcResult generated = mvc.perform(get("/api/v1/ledger/reports/trial-balance")
                        .header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Correlation-Id"))
                .andReturn();

        String generatedId = generated.getResponse().getHeader("X-Correlation-Id");
        assertThat(UUID.fromString(generatedId)).isNotNull();
        assertThat(output.getOut()).contains("[corr-check-987]");
        assertThat(output.getOut()).doesNotContain(token);
    }

    @Test
    void swagger_ui_and_openapi_docs_are_accessible_and_configured_public_key_enforced() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(result -> assertThat(result.getResponse().getContentAsString()).contains("/api/v1/ledger/capture"));

        mvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk());

        try (var is = new ClassPathResource("keys/module1-public.pem").getInputStream()) {
            RSAPublicKey key = RsaKeyConverters.x509().convert(is);
            NimbusJwtDecoder realDecoder = NimbusJwtDecoder.withPublicKey(key).build();
            String untrustedToken = TestJwt.token("PLATFORM_ADMIN", null, List.of(), Duration.ofMinutes(5));
            assertThatThrownBy(() -> realDecoder.decode(untrustedToken)).isInstanceOf(JwtException.class);
        }
    }
}
