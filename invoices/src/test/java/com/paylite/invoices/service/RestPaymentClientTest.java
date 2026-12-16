package com.paylite.invoices.service;

import com.paylite.invoices.exception.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RestPaymentClientTest {

    private static final String PAYMENT_URL = "http://payments.local/api/internal/payments/invoice/confirm";

    private MockRestServiceServer server;
    private RestPaymentClient paymentClient;
    private UUID invoiceId;
    private UUID merchantId;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://payments.local");
        server = MockRestServiceServer.bindTo(builder).build();
        paymentClient = new RestPaymentClient(builder.build(), "test-internal-token");
        invoiceId = UUID.randomUUID();
        merchantId = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    }

    @Test
    void sendsInvoiceNumberStableIdempotencyKeyAndInternalToken() {
        UUID paymentId = UUID.randomUUID();
        server.expect(requestTo(PAYMENT_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", invoiceId.toString()))
                .andExpect(header("X-Internal-Token", "test-internal-token"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {
                          "invoiceId": "%s",
                          "merchantId": "%s",
                          "invoiceNumber": "INV-0123456789abcdef0123456789abcdef",
                          "amount": 118.00,
                          "currency": "INR",
                          "method": "CARD"
                        }
                        """.formatted(invoiceId, merchantId)))
                .andRespond(withSuccess("""
                        {"paymentId":"%s","status":"CAPTURED","code":null}
                        """.formatted(paymentId), MediaType.APPLICATION_JSON));

        PaymentClient.PaymentResult result = paymentClient.pay(new PaymentClient.PaymentRequest(
                invoiceId, merchantId,
                "INV-0123456789abcdef0123456789abcdef", new BigDecimal("118.00"),
                "INR", "CARD", "4111111111111111", "12", "2030", "123", null));

        assertThat(result.paymentId()).isEqualTo(paymentId);
        assertThat(result.status()).isEqualTo(PaymentClient.PaymentStatus.CAPTURED);
        server.verify();
    }

    @Test
    void mapsDownstreamValidationAndConflictResponsesWithoutForwardingBody() {
        expectDownstreamError(HttpStatus.BAD_REQUEST);
        expectDownstreamError(HttpStatus.CONFLICT);
        expectDownstreamError(HttpStatus.UNAUTHORIZED);
        expectDownstreamError(HttpStatus.SERVICE_UNAVAILABLE);

        assertDownstreamError(HttpStatus.BAD_REQUEST, "PAYMENT_REQUEST_INVALID");
        assertDownstreamError(HttpStatus.CONFLICT, "PAYMENT_OPERATION_CONFLICT");
        assertDownstreamError(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_SERVICE_AUTH_REJECTED");
        assertDownstreamError(HttpStatus.SERVICE_UNAVAILABLE, "PAYMENT_SERVICE_UNAVAILABLE");
        server.verify();
    }

    private void expectDownstreamError(HttpStatus status) {
        server.expect(requestTo(PAYMENT_URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(status)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"detail\":\"sensitive downstream message\"}"));
    }

    private void assertDownstreamError(HttpStatus expectedStatus, String expectedCode) {
        assertThatThrownBy(() -> paymentClient.pay(new PaymentClient.PaymentRequest(
                invoiceId, UUID.randomUUID(), "INV-test", new BigDecimal("1.00"),
                "INR", "CARD", "4111111111111111", "12", "2030", "123", null)))
                .isInstanceOf(ApiException.class)
                .hasMessageNotContaining("sensitive downstream message")
                .satisfies(exception -> {
                    ApiException apiException = (ApiException) exception;
                    assertThat(apiException.getStatus()).isEqualTo(expectedStatus);
                    assertThat(apiException.getCode()).isEqualTo(expectedCode);
                });
    }
}
