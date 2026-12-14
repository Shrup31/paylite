package com.paylite.payments;

import com.paylite.payments.repository.PaymentRepository;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "paylite.internal.token=invoice-test-token",
        "paylite.ledger.mode=fake"
})
@AutoConfigureMockMvc
class PaymentInvoiceIntegrationTest {

    private static final String BASE_URL =
            "/api/internal/payments/invoice";

    private static final String TOKEN =
            "invoice-test-token";

    private static final String MERCHANT_ID =
            "550e8400-e29b-41d4-a716-446655440000";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PaymentRepository paymentRepository;

    // Verify successful combined card payment.
    @Test
    void shouldCaptureCardPayment() throws Exception {

        String invoiceId = newKey();

        pay(invoiceId, cardBody(
                invoiceId, "4111111111111111"
        ))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CAPTURED"))
                .andExpect(jsonPath("$.paymentId").exists());
    }

    // Verify successful combined UPI payment.
    @Test
    void shouldCaptureUpiPayment() throws Exception {

        String invoiceId = newKey();

        pay(invoiceId, upiBody(invoiceId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CAPTURED"));
    }

    // Verify declined payments return a failure code.
    @Test
    void shouldReturnDeclineReason() throws Exception {

        String invoiceId = newKey();

        pay(invoiceId, cardBody(
                invoiceId, "4000000000000002"
        ))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.code").value("DECLINED"));
    }

    // Verify repeated requests do not create another payment.
    @Test
    void shouldReplayExistingPayment() throws Exception {

        String invoiceId = newKey();
        String body = upiBody(invoiceId);

        long before = paymentRepository.count();

        MvcResult first = pay(invoiceId, body)
                .andExpect(status().isOk())
                .andReturn();

        MvcResult second = pay(invoiceId, body)
                .andExpect(status().isOk())
                .andReturn();

        assertEquals(
                first.getResponse().getContentAsString(),
                second.getResponse().getContentAsString()
        );

        assertEquals(before + 1, paymentRepository.count());
    }

    // Verify separate initiation and confirmation.
    @Test
    void shouldInitiateAndConfirmSeparately() throws Exception {

        String invoiceId = newKey();

        MvcResult result = mockMvc.perform(
                        post(BASE_URL + "/initiate")
                                .header("X-Internal-Token", TOKEN)
                                .header("Idempotency-Key", invoiceId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(initiateBody(invoiceId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("CREATED"))
                .andReturn();

        String paymentId = objectMapper
                .readTree(result.getResponse().getContentAsString())
                .get("paymentId")
                .asString();

        mockMvc.perform(
                        post(BASE_URL + "/" + paymentId + "/confirm")
                                .header("X-Internal-Token", TOKEN)
                                .header("Idempotency-Key", invoiceId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(upiBody(invoiceId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CAPTURED"))
                .andExpect(jsonPath("$.paymentId").value(paymentId));
    }

    // Verify confirmation cannot create an uninitiated payment.
    @Test
    void shouldRejectUninitiatedPayment() throws Exception {

        String invoiceId = newKey();

        long before = paymentRepository.count();

        mockMvc.perform(
                        post(BASE_URL + "/" + newKey() + "/confirm")
                                .header("X-Internal-Token", TOKEN)
                                .header("Idempotency-Key", invoiceId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(upiBody(invoiceId)))
                .andExpect(status().isNotFound());

        assertEquals(before, paymentRepository.count());
    }

    // Verify confirmation rejects an unrelated payment ID.
    @Test
    void shouldRejectMismatchedPaymentId() throws Exception {

        String invoiceId = newKey();

        mockMvc.perform(
                        post(BASE_URL + "/initiate")
                                .header("X-Internal-Token", TOKEN)
                                .header("Idempotency-Key", invoiceId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(initiateBody(invoiceId)))
                .andExpect(status().isCreated());

        long before = paymentRepository.count();

        mockMvc.perform(
                        post(BASE_URL + "/" + newKey() + "/confirm")
                                .header("X-Internal-Token", TOKEN)
                                .header("Idempotency-Key", invoiceId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(upiBody(invoiceId)))
                .andExpect(status().isConflict());

        assertEquals(before, paymentRepository.count());
    }

    // Verify requests without an internal token are rejected.
    @Test
    void shouldRejectMissingToken() throws Exception {

        String invoiceId = newKey();

        mockMvc.perform(
                        post(BASE_URL + "/confirm")
                                .header("Idempotency-Key", invoiceId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(upiBody(invoiceId)))
                .andExpect(status().isUnauthorized());
    }

    // Verify incorrect internal tokens are rejected.
    @Test
    void shouldRejectInvalidToken() throws Exception {

        String invoiceId = newKey();

        mockMvc.perform(
                        post(BASE_URL + "/confirm")
                                .header("X-Internal-Token", "wrong-token")
                                .header("Idempotency-Key", invoiceId)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(upiBody(invoiceId)))
                .andExpect(status().isUnauthorized());
    }

    // Verify the idempotency key must match the invoice ID.
    @Test
    void shouldRejectInvalidIdempotencyKey() throws Exception {

        pay(newKey(), upiBody(newKey()))
                .andExpect(status().isBadRequest());
    }

    // Verify invalid card credentials are rejected.
    @Test
    void shouldRejectInvalidCard() throws Exception {

        String invoiceId = newKey();

        pay(invoiceId, cardBody(
                invoiceId, "1234567890123456"
        ))
                .andExpect(status().isBadRequest());
    }

    private org.springframework.test.web.servlet.ResultActions pay(
            String key,
            String body
    ) throws Exception {

        return mockMvc.perform(
                post(BASE_URL + "/confirm")
                        .header("X-Internal-Token", TOKEN)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
        );
    }

    private String newKey() {
        return UUID.randomUUID().toString();
    }

    private String initiateBody(String invoiceId) {
        return """
                {
                    "invoiceId": "%s",
                    "merchantId": "%s",
                    "invoiceNumber": "INV-%s",
                    "amount": 1000.00,
                    "currency": "INR",
                    "method": "UPI"
                }
                """.formatted(invoiceId, MERCHANT_ID, invoiceId);
    }

    private String upiBody(String invoiceId) {
        return """
                {
                    "invoiceId": "%s",
                    "merchantId": "%s",
                    "invoiceNumber": "INV-%s",
                    "amount": 1000.00,
                    "currency": "INR",
                    "method": "UPI",
                    "upiId": "success@bank"
                }
                """.formatted(invoiceId, MERCHANT_ID, invoiceId);
    }

    private String cardBody(
            String invoiceId,
            String cardNumber
    ) {
        return """
                {
                    "invoiceId": "%s",
                    "merchantId": "%s",
                    "invoiceNumber": "INV-%s",
                    "amount": 1000.00,
                    "currency": "INR",
                    "method": "CARD",
                    "cardNumber": "%s",
                    "expiryMonth": "12",
                    "expiryYear": "2099",
                    "cvv": "123"
                }
                """.formatted(
                invoiceId, MERCHANT_ID, invoiceId, cardNumber
        );
    }
}