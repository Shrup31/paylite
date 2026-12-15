
package com.paylite.invoices.service;

import com.paylite.invoices.exception.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.slf4j.MDC;

import java.util.UUID;

@Component
@ConditionalOnProperty(name = "paylite.payment.mode", havingValue = "rest")
public class RestPaymentClient implements PaymentClient {

    private final RestClient restClient;
    private final String internalToken;

    public RestPaymentClient(
            @Qualifier("paymentRestClient") RestClient paymentRestClient,
            @Value("${paylite.payment.internal-token:}") String internalToken) {

        this.restClient = paymentRestClient;
        this.internalToken = internalToken;
    }

    @Override
    public PaymentResult pay(PaymentRequest request) {

        if (internalToken == null || internalToken.isBlank()) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "PAYMENT_SERVICE_AUTH_NOT_CONFIGURED",
                    "Payment service authentication is not configured");
        }

        try {
            RemotePaymentResult result = restClient.post()
                    .uri("/api/internal/payments/invoice/confirm")
                    .header("Idempotency-Key", request.invoiceId().toString())
                    .header("X-Internal-Token", internalToken)
                    .header("X-Correlation-Id",
                            MDC.get("correlationId") == null ? "" : MDC.get("correlationId"))
                    .body(request)
                    .retrieve()
                    .body(RemotePaymentResult.class);

            if (result == null || result.paymentId() == null || result.status() == null) {
                throw new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "PAYMENT_SERVICE_INVALID_RESPONSE",
                        "Payment service returned an invalid response");
            }

            return new PaymentResult(
                    result.paymentId(),
                    result.status(),
                    result.code());

        } catch (RestClientException exception) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "PAYMENT_SERVICE_UNAVAILABLE",
                    "Payment service is unavailable");
        }
    }

    private record RemotePaymentResult(
            UUID paymentId,
            PaymentStatus status,
            String code) {
    }
}
