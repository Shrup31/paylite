package com.paylite.payments.integration.ledger;

import com.paylite.payments.exception.PaymentException;

import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

@Component
@ConditionalOnProperty(
        name = "paylite.ledger.mode",
        havingValue = "real"
)
public class RestLedgerClient implements LedgerClient {

    private final RestClient restClient;
    private final String serviceToken;

    public RestLedgerClient(
            @Value("${paylite.ledger.base-url}")
            String baseUrl,

            @Value("${paylite.ledger.service-token}")
            String serviceToken,

            @Value("${paylite.ledger.connect-timeout:3s}")
            Duration connectTimeout,

            @Value("${paylite.ledger.read-timeout:5s}")
            Duration readTimeout
    ) {
        if (!isValidBaseUrl(baseUrl)) {
            throw new IllegalArgumentException(
                    "In real Ledger mode, set PAYLITE_LEDGER_BASE_URL " +
                    "(paylite.ledger.base-url) to an absolute HTTP(S) URL with a host."
            );
        }

        if (serviceToken.isBlank()) {
            throw new IllegalArgumentException(
                    "Ledger service token is required."
            );
        }

        this.serviceToken = serviceToken;

        // Configure connection and response timeouts.
        SimpleClientHttpRequestFactory factory =
                new SimpleClientHttpRequestFactory();

        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);

        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .build();
    }

    // Validate before accepting payments. Never include a supplied URL in an error.
    private static boolean isValidBaseUrl(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            URI uri = new URI(value);
            return ("http".equalsIgnoreCase(uri.getScheme())
                    || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null
                    && uri.getRawUserInfo() == null
                    && uri.getRawQuery() == null
                    && uri.getRawFragment() == null
                    && uri.getPort() != 0 && uri.getPort() <= 65535;
        } catch (URISyntaxException invalidUrl) {
            return false;
        }
    }

    @Override
    public UUID capture(
            UUID paymentId,
            UUID merchantId,
            String currency,
            BigDecimal gross,
            BigDecimal fee,
            BigDecimal net
    ) {
        LedgerRequest request = new LedgerRequest(
                merchantId,
                currency,
                gross,
                fee,
                net,
                "Payment capture: " + paymentId
        );

        return postTransaction(
                "/api/v1/ledger/capture",
                "capture:" + paymentId,
                request
        );
    }

    @Override
    public UUID refund(
            UUID refundId,
            UUID paymentId,
            UUID merchantId,
            String currency,
            BigDecimal gross,
            BigDecimal fee,
            BigDecimal net
    ) {
        LedgerRequest request = new LedgerRequest(
                merchantId,
                currency,
                gross,
                fee,
                net,
                "Payment refund: " + paymentId
        );

        return postTransaction(
                "/api/v1/ledger/refund",
                "refund:" + refundId,
                request
        );
    }

    // Sends the transaction and retrieves its Ledger reference.
    private UUID postTransaction(
            String endpoint,
            String idempotencyKey,
            LedgerRequest request
    ) {
        String correlationId = MDC.get("correlationId");

        if (correlationId == null
                || !correlationId.matches("[A-Za-z0-9._-]{1,64}")) {
            correlationId = UUID.randomUUID().toString();
        }

        try {
            LedgerResponse response = restClient.post()
                    .uri(endpoint)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-Internal-Token", serviceToken)
                    .header("Idempotency-Key", idempotencyKey)
                    .header("X-Correlation-Id", correlationId)
                    .body(request)
                    .retrieve()
                    .body(LedgerResponse.class);

            if (response == null
                    || response.transactionId() == null) {
                throw ledgerUnavailable();
            }

            return response.transactionId();

        } catch (RestClientResponseException exception) {

            if ("/api/v1/ledger/refund".equals(endpoint)
                    && exception.getStatusCode().value() == 422
                    && isInsufficientBalance(exception)) {

                throw new PaymentException(
                        HttpStatus.UNPROCESSABLE_ENTITY,
                        "INSUFFICIENT_BALANCE",
                        "Merchant balance is insufficient for this refund."
                );
            }

            throw ledgerUnavailable();

        } catch (RestClientException _) {
            throw ledgerUnavailable();
        }
    }

    // Recognizes only the definitive Ledger rejection defined by the contract.
    private boolean isInsufficientBalance(
            RestClientResponseException exception
    ) {
        try {
            Map<?, ?> body = exception.getResponseBodyAs(Map.class);

            return body != null
                    && "INSUFFICIENT_BALANCE".equals(body.get("code"));

        } catch (RuntimeException _) {
            return false;
        }
    }

    // Returns a consistent error without exposing internal details.
    private PaymentException ledgerUnavailable() {
        return new PaymentException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "LEDGER_UNAVAILABLE",
                "Ledger transaction could not be completed."
        );
    }
}
