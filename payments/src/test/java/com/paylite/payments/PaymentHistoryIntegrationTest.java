package com.paylite.payments;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class PaymentHistoryIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    private static final String MERCHANT_ID =
            "550e8400-e29b-41d4-a716-446655440000";

    private static final String USER_ID =
            "11111111-1111-4111-8111-111111111111";

    // Verify that an authenticated merchant can retrieve payment history.
    @Test
    void shouldReturnPaymentHistory() throws Exception {

        mockMvc.perform(get("/api/payments")
                        .with(jwt()
                                .jwt(token -> token
                                        .subject(USER_ID)
                                        .claim("userId", USER_ID)
                                        .claim("merchantId", MERCHANT_ID)
                                        .claim("role", "MERCHANT_ADMIN"))
                                .authorities(new SimpleGrantedAuthority(
                                        "PAYMENT_READ"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20));
    }

    // Verify that unauthenticated requests are rejected.
    @Test
    void shouldRejectUnauthenticatedRequest() throws Exception {

        mockMvc.perform(get("/api/payments"))
                .andExpect(status().isUnauthorized());
    }

    // Verify that merchants without read permission cannot access history.
    @Test
    void shouldRejectMissingReadPermission() throws Exception {

        mockMvc.perform(get("/api/payments")
                        .with(jwt()
                                .jwt(token -> token
                                        .subject(USER_ID)
                                        .claim("userId", USER_ID)
                                        .claim("merchantId", MERCHANT_ID)
                                        .claim("role", "MERCHANT_STAFF"))
                                .authorities(new SimpleGrantedAuthority(
                                        "PAYMENT_CREATE"))))
                .andExpect(status().isForbidden());
    }

    // Verify that invalid pagination parameters are rejected.
    @Test
    void shouldRejectInvalidPageSize() throws Exception {

        mockMvc.perform(get("/api/payments")
                        .param("size", "101")
                        .with(jwt()
                                .jwt(token -> token
                                        .subject(USER_ID)
                                        .claim("userId", USER_ID)
                                        .claim("merchantId", MERCHANT_ID)
                                        .claim("role", "MERCHANT_ADMIN"))
                                .authorities(new SimpleGrantedAuthority(
                                        "PAYMENT_READ"))))
                .andExpect(status().isBadRequest());
    }

    // Verify that another merchant cannot retrieve an unavailable payment.
    @Test
    void shouldReturnNotFoundForUnavailablePayment() throws Exception {

        mockMvc.perform(get(
                        "/api/payments/99999999-9999-4999-8999-999999999999")
                        .with(jwt()
                                .jwt(token -> token
                                        .subject(USER_ID)
                                        .claim("userId", USER_ID)
                                        .claim("merchantId", MERCHANT_ID)
                                        .claim("role", "MERCHANT_ADMIN"))
                                .authorities(new SimpleGrantedAuthority(
                                        "PAYMENT_READ"))))
                .andExpect(status().isNotFound());
    }
}