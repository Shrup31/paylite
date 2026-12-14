package com.paylite.payments;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "paylite.ledger.mode=fake")
@AutoConfigureMockMvc
class PaymentErrorIntegrationTest {

    private static final String BASE_URL = "/api/payments";

    private static final String MERCHANT_ID =
            "550e8400-e29b-41d4-a716-446655440000";

    private static final String USER_ID =
            "11111111-1111-4111-8111-111111111111";

    private static final String CORRELATION_ID =
            "payment-error-regression";

    private static final String VALID_BODY = """
            {
                "amount": 1000.00,
                "currency": "INR",
                "method": "CARD",
                "merchantReference": "ERROR-TEST"
            }
            """;

    @Autowired
    private MockMvc mockMvc;

    // Verifies that negative amounts return a validation error code.
    @Test
    void shouldRejectNegativeAmount() throws Exception {

        String body = VALID_BODY.replace("1000.00", "-100.00");

        assertBadRequest(
                createRequest(body),
                "VALIDATION_FAILED"
        );
    }

    // Verifies that unsupported currencies return a validation error code.
    @Test
    void shouldRejectUnsupportedCurrency() throws Exception {

        String body = VALID_BODY.replace("INR", "XYZ");

        assertBadRequest(
                createRequest(body),
                "VALIDATION_FAILED"
        );
    }

    // Verifies that unsupported payment methods return a validation error code.
    @Test
    void shouldRejectUnsupportedMethod() throws Exception {

        String body = VALID_BODY.replace("CARD", "INVALID");

        assertBadRequest(
                createRequest(body),
                "VALIDATION_FAILED"
        );
    }

    // Verifies that missing required fields return a validation error code.
    @Test
    void shouldRejectMissingRequiredFields() throws Exception {

        String body = """
                {
                    "currency": "INR",
                    "method": "CARD"
                }
                """;

        assertBadRequest(
                createRequest(body),
                "VALIDATION_FAILED"
        );
    }

    // Verifies that malformed JSON returns a standardized error code.
    @Test
    void shouldRejectMalformedJson() throws Exception {

        assertBadRequest(
                createRequest("{\"amount\":"),
                "INVALID_REQUEST_BODY"
        );
    }

    // Verifies that a missing idempotency header returns a standardized error code.
    @Test
    void shouldRejectMissingIdempotencyKey() throws Exception {

        MockHttpServletRequestBuilder request = post(BASE_URL)
                .contentType(MediaType.APPLICATION_JSON)
                .content(VALID_BODY)
                .with(authenticatedMerchant("PAYMENT_CREATE"));

        assertBadRequest(
                request,
                "MISSING_HEADER"
        );
    }

    // Verifies that invalid UUID parameters return a standardized error code.
    @Test
    void shouldRejectInvalidPaymentId() throws Exception {

        MockHttpServletRequestBuilder request =
                get(BASE_URL + "/not-a-uuid")
                        .with(authenticatedMerchant("PAYMENT_READ"));

        assertBadRequest(
                request,
                "INVALID_PARAMETER"
        );
    }

    // Builds an authenticated payment initiation request.
    private MockHttpServletRequestBuilder createRequest(String body) {

        return post(BASE_URL)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .with(authenticatedMerchant("PAYMENT_CREATE"));
    }

    // Creates a merchant JWT with the required permission.
    private JwtRequestPostProcessor authenticatedMerchant(String permission) {

        return jwt()
                .jwt(token -> token
                        .subject(USER_ID)
                        .claim("userId", USER_ID)
                        .claim("merchantId", MERCHANT_ID)
                        .claim("role", "MERCHANT_ADMIN"))
                .authorities(new SimpleGrantedAuthority(permission));
    }

    // Verifies HTTP status, problem details, error code and correlation ID.
    private void assertBadRequest(
            MockHttpServletRequestBuilder request,
            String expectedCode
    ) throws Exception {

        mockMvc.perform(request
                        .header("X-Correlation-Id", CORRELATION_ID))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(
                        MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.title").exists())
                .andExpect(jsonPath("$.detail").exists())
                .andExpect(jsonPath("$.code").value(expectedCode))
                .andExpect(jsonPath("$.correlationId").value(CORRELATION_ID))
                .andExpect(header().string(
                        "X-Correlation-Id",
                        CORRELATION_ID
                ));
    }
}
