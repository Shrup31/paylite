package com.paylite.ledger;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paylite.ledger.dto.Requests.CaptureRequest;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.filter.CorrelationIdFilter;
import com.paylite.ledger.repository.PostingReferenceRepository;
import com.paylite.ledger.service.LedgerService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestSecurityConfig.class)
@ExtendWith(OutputCaptureExtension.class)
class LedgerLoggingIT {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired LedgerService ledger;
    @Autowired PostingReferenceRepository references;
    @Autowired PlatformTransactionManager transactions;
    @Value("${paylite.ledger.internal-token}") String token;

    private ResultActions send(String operation, String key, String trace, String body) throws Exception {
        return mvc.perform(post("/api/v1/ledger/" + operation)
                .header("X-Internal-Token", token)
                .header("Idempotency-Key", key)
                .header("X-Correlation-Id", trace)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void distinguishesCommitReplayAndConflictWithoutFinancialInputs(CapturedOutput output) throws Exception {
        UUID merchant = UUID.randomUUID();
        String key = "capture:" + UUID.randomUUID();
        String body = """
                {"merchantId":"%s","currency":"INR","amount":98765.43,"fee":20,"net":98745.43,
                 "description":"private-order-marker"}
                """.formatted(merchant);
        var response = send("capture", key, "demo-create", body)
                .andExpect(status().isCreated()).andReturn().getResponse();
        String id = mapper.readTree(response.getContentAsString()).get("transactionId").asText();
        send("capture", key, "demo-retry", body).andExpect(status().isOk());
        send("capture", key, "demo-conflict", body.replace("private-order-marker", "other"))
                .andExpect(status().isConflict());

        assertThat(output.getAll()).containsOnlyOnce("event=posting_committed type=CAPTURE txId=" + id)
                .contains("event=posting_replayed type=CAPTURE txId=" + id, "entries=3",
                        "[demo-create]", "[demo-retry]", "[demo-conflict]",
                        "route=/api/v1/ledger/capture status=201 code=- durationMs=",
                        "status=409 code=IDEMPOTENCY_KEY_REUSED")
                .doesNotContain(key, token, merchant.toString(), "private-order-marker", "98765.43", "98745.43");
        assertThat(MDC.get("ledgerErrorCode")).isNull();
        assertThat(MDC.get("correlationId")).isNull();
    }

    @Test
    void rejectedRefundIsRememberedWithoutPostingIt(CapturedOutput output) throws Exception {
        UUID merchant = UUID.randomUUID();
        String capture = """
                {"merchantId":"%s","currency":"INR","amount":1000,"fee":20,"net":980}
                """.formatted(merchant);
        String refund = """
                {"merchantId":"%s","currency":"INR","amount":1000,"fee":0,"net":1000}
                """.formatted(merchant);
        send("capture", "capture:" + merchant, "demo-fund", capture).andExpect(status().isCreated());
        String key = "refund:" + UUID.randomUUID();
        send("refund", key, "demo-reject", refund).andExpect(status().isUnprocessableEntity());
        send("refund", key, "demo-repeat", refund).andExpect(status().isUnprocessableEntity());
        assertThat(output.getAll()).containsOnlyOnce("event=refund_rejection_saved")
                .containsOnlyOnce("event=refund_rejection_replayed")
                .contains("status=422 code=INSUFFICIENT_BALANCE")
                .doesNotContain("event=posting_committed type=REFUND", key);
    }

    @Test
    void aFlushedButRolledBackPostingNeverReportsSuccess(CapturedOutput output) {
        String key = "capture:" + UUID.randomUUID();
        var request = new CaptureRequest(UUID.randomUUID(), Currency.INR, BigDecimal.TEN,
                BigDecimal.ZERO, BigDecimal.TEN, null);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            ledger.capture(key, request);
            assertThat(references.findByReferenceId(key)).isPresent();
            status.setRollbackOnly();
        });
        assertThat(references.findByReferenceId(key)).isEmpty();
        assertThat(output.getAll()).doesNotContain("event=posting_committed");
    }

    @Test
    void securityRejectionOmitsRawPathQueryAndCredentials(CapturedOutput output) throws Exception {
        UUID account = UUID.randomUUID();
        mvc.perform(get("/api/v1/ledger/accounts/" + account + "/balance?marker=private-query")
                        .header("Authorization", "Bearer private-token-marker")
                        .header("X-Correlation-Id", "demo-auth"))
                .andExpect(status().isUnauthorized());
        assertThat(output.getAll()).contains("[demo-auth]", "status=401 code=UNAUTHORIZED")
                .doesNotContain(account.toString(), "private-query", "private-token-marker");
    }

    @Test
    void escapingFailureDoesNotLogDefault200OrLeakContext(CapturedOutput output) {
        var request = new MockHttpServletRequest("GET", "/private-marker");
        request.addHeader("X-Correlation-Id", "demo-abort");
        var response = new MockHttpServletResponse();
        assertThatThrownBy(() -> new CorrelationIdFilter().doFilter(request, response, (req, res) -> {
            throw new IOException("private-message");
        })).isInstanceOf(IOException.class);
        assertThat(output.getAll()).contains("[demo-abort]", "event=http_aborted", "exception=IOException")
                .doesNotContain("status=200", "private-marker", "private-message");
        assertThat(MDC.get("correlationId")).isNull();
    }
}
