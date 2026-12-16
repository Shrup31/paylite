package com.paylite.ledger;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.service.AccountService;
import com.paylite.ledger.service.BalanceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ledgerlegacybearer;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DEFAULT_NULL_ORDERING=HIGH;INIT=CREATE SCHEMA IF NOT EXISTS ledger",
        "paylite.ledger.legacy-bearer-enabled=true",
        "paylite.ledger.internal-token=synthetic-only-compatibility-token-0123456789"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestSecurityConfig.class)
class LedgerLegacyBearerIT {
    @Value("${paylite.ledger.internal-token}")
    String token;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired AccountService accounts;
    @Autowired BalanceService balances;

    @Test
    void existingPaymentsHeaderPostsAndReplaysWithoutChangingLedgerRules() throws Exception {
        UUID merchant = UUID.randomUUID();
        String captureKey = "capture:" + UUID.randomUUID();
        String capture = """
                {"merchantId":"%s","currency":"INR","amount":1000,"fee":20,"net":980,"description":"compat capture"}
                """.formatted(merchant);
        var created = mvc.perform(post("/api/v1/ledger/capture")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", captureKey).contentType(MediaType.APPLICATION_JSON)
                        .content(capture))
                .andExpect(status().isCreated()).andReturn();
        String tx = mapper.readTree(created.getResponse().getContentAsString()).path("transactionId").asText();

        // Header format is not part of the request fingerprint.
        mvc.perform(post("/api/v1/ledger/capture")
                        .header("X-Internal-Token", token)
                        .header("Idempotency-Key", captureKey).contentType(MediaType.APPLICATION_JSON)
                        .content(capture))
                .andExpect(status().isOk()).andExpect(jsonPath("$.transactionId").value(tx))
                .andExpect(jsonPath("$.idempotentReplay").value(true));

        String refundKey = "refund:" + UUID.randomUUID();
        String refund = """
                {"merchantId":"%s","currency":"INR","amount":400,"fee":0,"net":400}
                """.formatted(merchant);

        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/api/v1/ledger/refund")
                            .header("Authorization", "Bearer " + token)
                            .header("Idempotency-Key", refundKey).contentType(MediaType.APPLICATION_JSON)
                            .content(refund))
                    .andExpect(i == 0 ? status().isCreated() : status().isOk());
        }

        var account = accounts.merchantAccount(merchant, Currency.INR);
        assertThat(balances.compute(account)).isEqualByComparingTo("580.00");
        mvc.perform(get("/api/v1/ledger/accounts/{id}/balance", account.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());

        String merchantJwt = TestJwt.token("MERCHANT_ADMIN", merchant, List.of("LEDGER_READ"), Duration.ofMinutes(5));
        mvc.perform(get("/api/v1/ledger/accounts/{id}/balance", account.getId())
                        .header("Authorization", "Bearer " + merchantJwt))
                .andExpect(status().isOk()).andExpect(jsonPath("$.balance").value(580.0));
    }

    @Test
    void compatibilityRejectsWrongDuplicateMixedAndUserCredentials() throws Exception {
        String adminJwt = TestJwt.token("PLATFORM_ADMIN", null,
                TestJwt.ADMIN_GRANTS, Duration.ofMinutes(5));
        for (String path : List.of("/api/v1/ledger/capture", "/api/v1/ledger/refund")) {
            for (var request : List.of(
                    post(path), post(path).header("Authorization", "Bearer wrong"),
                    post(path).header("Authorization", "Bearer " + adminJwt),
                    post(path).header("Authorization", "Basic " + token),
                    post(path).header("Authorization", "Bearer " + token, "Bearer " + token),
                    post(path).header("Authorization", "Bearer " + token)
                            .header("X-Internal-Token", token),
                    post(path).header("X-Internal-Token", token, token))) {
                mvc.perform(request).andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
            }
        }
    }
}
