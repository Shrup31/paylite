package com.paylite.ledger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestSecurityConfig.class)
class LedgerApiIT {
    @Autowired
    MockMvc mvc;

    private String admin() {
        return "Bearer " + TestJwt.token("PLATFORM_ADMIN", null, List.of(), Duration.ofHours(1));
    }

    @Test
    void capture_then_replay_is_idempotent() throws Exception {
        UUID merchant = UUID.randomUUID();
        String body = """
                {"merchantId":"%s","currency":"INR","amount":1000.00,"fee":20.00,"net":980.00}
                """.formatted(merchant);
        mvc.perform(post("/api/v1/ledger/capture").header("Authorization", admin()).header("Idempotency-Key", "test-" + merchant).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated()).andExpect(jsonPath("$.entries.length()").value(3));
        mvc.perform(post("/api/v1/ledger/capture").header("Authorization", admin()).header("Idempotency-Key", "test-" + merchant).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.idempotentReplay").value(true));
    }

    @Test
    void unbalanced_capture_returns_problem_details() throws Exception {
        String body = """
                {"merchantId":"%s","currency":"INR","amount":1000.00,"fee":20.00,"net":970.00}
                """.formatted(UUID.randomUUID());
        mvc.perform(post("/api/v1/ledger/capture").header("Authorization", admin()).header("Idempotency-Key", "bad-" + UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("UNBALANCED_TRANSACTION"));
    }
}
