package com.paylite.payments;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

import static org.springframework.security.test.web.servlet.request
        .SecurityMockMvcRequestPostProcessors.jwt;

import static org.springframework.test.web.servlet.request
        .MockMvcRequestBuilders.*;

import static org.springframework.test.web.servlet.result
        .MockMvcResultMatchers.*;

@SpringBootTest(properties = "paylite.ledger.mode=fake")
@AutoConfigureMockMvc
class PaymentFinalIntegrationTest {

    private static final String BASE_URL = "/api/payments";

    private static final String MERCHANT_ID =
            "550e8400-e29b-41d4-a716-446655440000";

    private static final String USER_ID =
            "11111111-1111-4111-8111-111111111111";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    // Verifies the additional history fields.
    @Test
    void shouldReturnCompletePaymentHistory() throws Exception {

        String paymentId = createPayment();

        mockMvc.perform(get(BASE_URL + "/" + paymentId)
                        .with(jwt()
                                .jwt(token -> token
                                        .subject(USER_ID)
                                        .claim("userId", USER_ID)
                                        .claim("merchantId", MERCHANT_ID)
                                        .claim("role", "MERCHANT_ADMIN"))
                                .authorities(
                                        new SimpleGrantedAuthority(
                                                "PAYMENT_READ"
                                        )
                                )))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentId").value(paymentId))
                .andExpect(jsonPath("$.merchantId").value(MERCHANT_ID))
                .andExpect(jsonPath("$.createdAt").exists())
                .andExpect(jsonPath("$.updatedAt").exists())
                .andExpect(jsonPath("$.status").value("CREATED"));
    }

    // Verifies incoming correlation IDs are preserved.
    @Test
    void shouldPreserveCorrelationId() throws Exception {

        mockMvc.perform(get(BASE_URL)
                        .header("X-Correlation-Id", "payment-test-001")
                        .with(jwt()
                                .jwt(token -> token
                                        .subject(USER_ID)
                                        .claim("userId", USER_ID)
                                        .claim("merchantId", MERCHANT_ID)
                                        .claim("role", "MERCHANT_ADMIN"))
                                .authorities(
                                        new SimpleGrantedAuthority(
                                                "PAYMENT_READ"
                                        )
                                )))
                .andExpect(status().isOk())
                .andExpect(header().string(
                        "X-Correlation-Id",
                        "payment-test-001"
                ));
    }

    // Verifies standardized errors contain a correlation ID.
    @Test
    void shouldReturnCorrelationIdInError() throws Exception {

        mockMvc.perform(get(BASE_URL)
                        .param("size", "101")
                        .header("X-Correlation-Id", "payment-error-001")
                        .with(jwt()
                                .jwt(token -> token
                                        .subject(USER_ID)
                                        .claim("userId", USER_ID)
                                        .claim("merchantId", MERCHANT_ID)
                                        .claim("role", "MERCHANT_ADMIN"))
                                .authorities(
                                        new SimpleGrantedAuthority(
                                                "PAYMENT_READ"
                                        )
                                )))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_FILTER"))
                .andExpect(jsonPath("$.correlationId")
                        .value("payment-error-001"));
    }

    // Creates a payment through the public API.
    private String createPayment() throws Exception {

        String body = """
                {
                    "amount": 1000.00,
                    "currency": "INR",
                    "method": "CARD",
                    "merchantReference": "FINAL-TEST"
                }
                """;

        MvcResult result = mockMvc.perform(post(BASE_URL)
                        .header(
                                "Idempotency-Key",
                                UUID.randomUUID().toString()
                        )
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
                        .with(jwt()
                                .jwt(token -> token
                                        .subject(USER_ID)
                                        .claim("userId", USER_ID)
                                        .claim("merchantId", MERCHANT_ID)
                                        .claim("role", "MERCHANT_ADMIN"))
                                .authorities(
                                        new SimpleGrantedAuthority(
                                                "PAYMENT_CREATE"
                                        )
                                )))
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(
                result.getResponse().getContentAsString()
        ).get("paymentId").asString();
    }
}