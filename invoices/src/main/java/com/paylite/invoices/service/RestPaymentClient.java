package com.paylite.invoices.service;

import com.paylite.invoices.exception.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.UUID;

@Component
@ConditionalOnProperty(
        name = "paylite.payment.mode",
        havingValue = "rest"
)
public class RestPaymentClient implements PaymentClient {

    private static final Logger log =
            LoggerFactory.getLogger(RestPaymentClient.class);

    private final RestClient restClient;
    private final String internalToken;

    public RestPaymentClient(
            @Qualifier("paymentRestClient")
            RestClient paymentRestClient,

            @Value("${paylite.payment.internal-token:}")
            String internalToken) {

        this.restClient = paymentRestClient;
        this.internalToken = internalToken;
    }

    @Override
    public PaymentResult pay(PaymentRequest request) {

        String correlationId = MDC.get("correlationId");

        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        }

        if (internalToken == null || internalToken.isBlank()) {

            log.error(
                    "Payment authentication is not configured. " +
                            "invoiceId={}, correlationId={}",
                    request.invoiceId(),
                    correlationId
            );

            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "PAYMENT_SERVICE_AUTH_NOT_CONFIGURED",
                    "Payment service authentication is not configured"
            );
        }

        log.info(
                "Sending invoice payment request. " +
                        "invoiceId={}, correlationId={}",
                request.invoiceId(),
                correlationId
        );

        try {

            RemotePaymentResult result = restClient.post()
                    .uri("/api/internal/payments/invoice/confirm")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .header(
                            "Idempotency-Key",
                            request.invoiceId().toString()
                    )
                    .header("X-Internal-Token", internalToken)
                    .header("X-Correlation-Id", correlationId)
                    .body(request)
                    .retrieve()
                    .body(RemotePaymentResult.class);

            if (result == null
                    || result.paymentId() == null
                    || result.status() == null) {

                log.error(
                        "Invalid response received from Payments. " +
                                "invoiceId={}, correlationId={}",
                        request.invoiceId(),
                        correlationId
                );

                throw new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "PAYMENT_SERVICE_INVALID_RESPONSE",
                        "Payment service returned an invalid response"
                );
            }

            log.info(
                    "Payment response received. " +
                            "invoiceId={}, paymentId={}, status={}, " +
                            "correlationId={}",
                    request.invoiceId(),
                    result.paymentId(),
                    result.status(),
                    correlationId
            );

            return new PaymentResult(
                    result.paymentId(),
                    result.status(),
                    result.code()
            );

        } catch (RestClientResponseException exception) {

            int status = exception.getStatusCode().value();

            log.error(
                    "Invoice payment failed. " +
                            "HTTP status={}, invoiceId={}, " +
                            "correlationId={}, exception={}",
                    status,
                    request.invoiceId(),
                    correlationId,
                    exception.getClass().getSimpleName()
            );

            if (status == 400) {

                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "PAYMENT_REQUEST_INVALID",
                        "Payment request is invalid"
                );
            }

            if (status == 409) {

                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "PAYMENT_OPERATION_CONFLICT",
                        "Payment conflicts with an existing operation"
                );
            }

            if (status == 401 || status == 403) {

                throw new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "PAYMENT_SERVICE_AUTH_REJECTED",
                        "Payment service could not authenticate the request"
                );
            }

            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "PAYMENT_SERVICE_UNAVAILABLE",
                    "Payment service could not complete the request"
            );

        } catch (RestClientException exception) {

            Throwable rootCause = exception.getMostSpecificCause();

            log.error(
                    "Payment communication failed. " +
                            "invoiceId={}, correlationId={}, " +
                            "exception={}, rootCause={}",
                    request.invoiceId(),
                    correlationId,
                    exception.getClass().getSimpleName(),
                    rootCause.getClass().getSimpleName()
            );

            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "PAYMENT_SERVICE_UNAVAILABLE",
                    "Payment service is unavailable"
            );
        }
    }

    private record RemotePaymentResult(
            UUID paymentId,
            PaymentStatus status,
            String code
    ) {
    }
}