package com.paylite.ledger;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.repository.JournalEntryRepository;
import com.paylite.ledger.repository.JournalTransactionRepository;
import com.paylite.ledger.repository.PostingReferenceRepository;
import com.paylite.ledger.service.AccountService;
import com.paylite.ledger.service.BalanceService;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"paylite.ledger.legacy-bearer-enabled=false", "spring.datasource.url=jdbc:h2:mem:ledgercrossmodule;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DEFAULT_NULL_ORDERING=HIGH;INIT=CREATE SCHEMA IF NOT EXISTS ledger"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestSecurityConfig.class)
class LedgerCrossModuleIT {
    @Value("${paylite.ledger.internal-token}")
    String internalToken;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired AccountService accounts;
    @Autowired BalanceService balances;
    @Autowired PostingReferenceRepository references;

    private String bearer(String role, UUID merchant, List<String> grants) {
        return "Bearer " + TestJwt.token(role, merchant, grants, Duration.ofMinutes(5));
    }

    @Test void internal_token_preserves_fee_refund_fingerprint_and_role_boundaries() throws Exception {
        UUID merchant = UUID.randomUUID();
        String adminToken = bearer("PLATFORM_ADMIN", null, TestJwt.ADMIN_GRANTS);
        String captureKey = "capture:" + UUID.randomUUID();
        String capture = """
                {"merchantId":"%s","currency":"INR","amount":1000.00,"fee":20.00,"net":980.00,"description":"capture"}
                """.formatted(merchant);
        mvc.perform(post("/api/v1/ledger/capture").header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "   ").contentType(MediaType.APPLICATION_JSON).content(capture))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(post("/api/v1/ledger/capture").header("Authorization",
                        bearer("MERCHANT_ADMIN", UUID.randomUUID(), List.of("LEDGER_READ")))
                        .header("Idempotency-Key", captureKey).contentType(MediaType.APPLICATION_JSON).content(capture))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(post("/api/v1/ledger/capture").header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", captureKey).contentType(MediaType.APPLICATION_JSON).content(capture))
                .andExpect(status().isCreated());

        String refundKey = "refund:" + UUID.randomUUID();
        String refund = """
                {"merchantId":"%s","currency":"INR","amount":400.00,"fee":0.00,"net":400.00,"description":"refund"}
                """.formatted(merchant);
        var created = mvc.perform(post("/api/v1/ledger/refund").header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", refundKey).contentType(MediaType.APPLICATION_JSON).content(refund))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.totalDebit").value(400.0)).andReturn();
        String tx = mapper.readTree(created.getResponse().getContentAsString()).path("transactionId").asText();
        mvc.perform(post("/api/v1/ledger/refund").header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", refundKey).contentType(MediaType.APPLICATION_JSON)
                        .content(refund.replace("400.00","400.000")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.transactionId").value(tx))
                .andExpect(jsonPath("$.idempotentReplay").value(true));

        String changed = """
                {"merchantId":"%s","currency":"INR","amount":392.00,"fee":0.00,"net":392.00,"description":"refund"}
                """.formatted(merchant);
        mvc.perform(post("/api/v1/ledger/refund").header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", refundKey).contentType(MediaType.APPLICATION_JSON).content(changed))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertThat(references.findByReferenceId(refundKey).orElseThrow().getRequestFingerprint()).matches("[0-9a-f]{64}");
        assertThat(balances.compute(accounts.merchantAccount(merchant, Currency.INR))).isEqualByComparingTo("580.00");

        String finalRefund = """
                {"merchantId":"%s","currency":"INR","amount":580.00,"fee":0.00,"net":580.00,"description":"final refund"}
                """.formatted(merchant);
        mvc.perform(post("/api/v1/ledger/refund").header("X-Internal-Token", internalToken)
                        .header("Idempotency-Key", "refund:" + UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON).content(finalRefund))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.totalDebit").value(580.0));
        var account = accounts.merchantAccount(merchant, Currency.INR);
        assertThat(balances.compute(account)).isEqualByComparingTo("0.00");
        mvc.perform(get("/api/v1/ledger/accounts/{id}/balance", account.getId()).header("Authorization", adminToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.balance").value(0.0));
        mvc.perform(get("/api/v1/ledger/accounts/{id}/balance", account.getId()).header("Authorization",
                        bearer("PLATFORM_ADMIN", null, List.of())))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/ledger/refund").header("Authorization",
                        bearer("MERCHANT_STAFF", merchant, List.of("LEDGER_READ")))
                        .header("Idempotency-Key", refundKey).contentType(MediaType.APPLICATION_JSON).content(refund))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/ledger/accounts/{id}/balance", account.getId()).header("Authorization",
                        bearer("MERCHANT_ADMIN", merchant, List.of("LEDGER_READ"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.balance").value(0.0));
        mvc.perform(get("/api/v1/ledger/accounts/{id}/balance", account.getId()).header("Authorization",
                        bearer("MERCHANT_STAFF", merchant, List.of())))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/ledger/reports/trial-balance").header("Authorization",
                        bearer("PLATFORM_ADMIN", null, List.of("LEDGER_READ"))))
                .andExpect(status().isForbidden());
    }

    @Autowired JournalTransactionRepository transactions;
    @Autowired JournalEntryRepository entries;

    private ResultActions postMoney(String operation, String key,
                                                                        String body, String trace) throws Exception {
        return mvc.perform(post("/api/v1/ledger/" + operation).header("X-Internal-Token", internalToken)
                .header("Idempotency-Key", key).header("X-Correlation-Id", trace)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void fullRefundRejectionSurvivesFundingAndRequiresNewKey() throws Exception {
        var merchant = UUID.randomUUID();
        var key = "refund:" + UUID.randomUUID();
        String body = """
                {"merchantId":"%s","currency":"INR","amount":1000,"fee":0,"net":1000}
                """.formatted(merchant);
        postMoney("capture", "capture:" + UUID.randomUUID(),
                body.replace("\"fee\":0,\"net\":1000", "\"fee\":20,\"net\":980"), "seed")
                .andExpect(status().isCreated());
        var account = accounts.merchantAccount(merchant, Currency.INR);
        long txCount = transactions.count(), entryCount = entries.count(), refCount = references.count();
        postMoney("refund", key, body, "attempt").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_BALANCE"))
                .andExpect(jsonPath("$.transactionId").doesNotExist())
                .andExpect(jsonPath("$.correlationId").value("attempt"));
        var rejection = references.findByReferenceId(key).orElseThrow();
        assertThat(rejection.getTransactionId()).isNull();
        assertThat(rejection.getFailureCode()).isEqualTo("INSUFFICIENT_BALANCE");
        assertThat(transactions.count()).isEqualTo(txCount);
        assertThat(entries.count()).isEqualTo(entryCount);
        assertThat(balances.compute(account)).isEqualByComparingTo("980");

        postMoney("capture", "capture:" + UUID.randomUUID(), body.replace(":1000", ":20"), "fund")
                .andExpect(status().isCreated());
        postMoney("refund", key, body.replace(":1000", ":1000.000"), "replay")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("INSUFFICIENT_BALANCE"))
                .andExpect(header().string("X-Correlation-Id", "replay"))
                .andExpect(jsonPath("$.correlationId").value("replay"));
        postMoney("refund", key, body.replace(":1000", ":900"), "conflict")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"))
                .andExpect(jsonPath("$.correlationId").value("conflict"));
        assertThat(references.count()).isEqualTo(refCount + 2);
        assertThat(balances.compute(account)).isEqualByComparingTo("1000");
        postMoney("refund", "refund:" + UUID.randomUUID(), body, "new").andExpect(status().isCreated());
        assertThat(balances.compute(account)).isEqualByComparingTo("0");
    }

    @Test
    void invalidRefundNeverConsumesKey() throws Exception {
        String key = "refund:" + UUID.randomUUID();
        String body = """
                {"merchantId":"%s","currency":"USD","amount":10,"fee":0,"net":9}
                """.formatted(UUID.randomUUID());
        postMoney("refund", key, body.replace("\"fee\":0", "\"fee\":1"), "fee")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.correlationId").value("fee"));
        postMoney("refund", key, body, "net").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("UNBALANCED_TRANSACTION"));
        postMoney("refund", key, body.replace(":10", ":10.001"), "precision").andExpect(status().isBadRequest());
        assertThat(references.findByReferenceId(key)).isEmpty();
    }

    @Test
    void authenticationIsScopedAndErrorsCarryResolvedTrace() throws Exception {
        String admin = bearer("PLATFORM_ADMIN", null, TestJwt.ADMIN_GRANTS);
        for (String path : List.of("/api/v1/ledger/capture", "/api/v1/ledger/refund")) {
            for (var request : List.of(post(path), post(path).header("Authorization", admin),
                    post(path).header("X-Internal-Token", ""), post(path).header("X-Internal-Token", "wrong"),
                    post(path).header("X-Internal-Token", internalToken, internalToken),
                    post(path).header("Authorization", "Bearer " + internalToken))) {
                mvc.perform(request.header("X-Correlation-Id", "auth")).andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                        .andExpect(header().string("X-Correlation-Id", "auth"))
                        .andExpect(jsonPath("$.correlationId").value("auth"));
            }
        }
        String path = "/api/v1/ledger/accounts";
        mvc.perform(post(path).header("X-Internal-Token", internalToken)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("X-Internal-Token", internalToken)).andExpect(status().isUnauthorized());
        int i = admin.lastIndexOf('.') + 1;
        String tampered = admin.substring(0, i) + (admin.charAt(i) == 'A' ? 'B' : 'A') + admin.substring(i + 1);
        mvc.perform(get(path).header("Authorization", tampered)).andExpect(status().isUnauthorized());
        var denied = mvc.perform(get(path).header("Authorization", bearer("MERCHANT_STAFF", UUID.randomUUID(), List.of()))
                        .header("X-Correlation-Id", "bad trace!"))
                .andExpect(status().isForbidden()).andReturn().getResponse();
        String trace = denied.getHeader("X-Correlation-Id");
        assertThat(UUID.fromString(trace)).isNotNull();
        assertThat(mapper.readTree(denied.getContentAsString()).path("correlationId").asText()).isEqualTo(trace);
        assertThat(MDC.get("correlationId")).isNull();
    }

    @Test
    void paginationDefaultsBoundsAndEmptyResults() throws Exception {
        String path = "/api/v1/ledger/accounts";
        UUID merchant = UUID.randomUUID();
        String user = bearer("MERCHANT_ADMIN", merchant, List.of("LEDGER_READ"));
        for (String invalid : List.of("", "!", "x".repeat(65))) {
            var result = mvc.perform(get(path).header("Authorization", user).header("X-Correlation-Id", invalid)
                            .param("sort", "createdAt,desc"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.page").value(0))
                    .andExpect(jsonPath("$.size").value(20)).andExpect(jsonPath("$.content").isEmpty())
                    .andExpect(jsonPath("$.totalElements").value(0)).andExpect(jsonPath("$.totalPages").value(0))
                    .andExpect(jsonPath("$.first").value(true)).andExpect(jsonPath("$.last").value(true)).andReturn();
            assertThat(UUID.fromString(result.getResponse().getHeader("X-Correlation-Id"))).isNotNull();
        }
        mvc.perform(post(path).header("Authorization", bearer("PLATFORM_ADMIN", null, List.of()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"merchantId\":\"" + merchant + "\",\"currency\":\"USD\"}"))
                .andExpect(status().isCreated());
        mvc.perform(get(path).header("Authorization", user).param("sort", "createdAt,desc", "id,asc").param("page", "2147483647"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.first").value(false)).andExpect(jsonPath("$.last").value(true));
        for (String query : List.of("?page=-1", "?size=0", "?size=101", "?size=", "?page=abc")) {
            mvc.perform(get(path + query).header("Authorization", user)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(query.endsWith("abc") || query.endsWith("=") ? "MALFORMED_REQUEST" : "VALIDATION_FAILED"));
        }
    }
}
