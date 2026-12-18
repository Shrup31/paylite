package com.paylite.payments.integration.ledger;

import com.paylite.payments.exception.PaymentException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

@Component
@ConditionalOnProperty(name = "paylite.ledger.mode", havingValue = "real")
public class RestLedgerClient implements LedgerClient {

  private static final Logger LOGGER = LoggerFactory.getLogger(RestLedgerClient.class);

  private final RestClient restClient;
  private final String serviceToken;

  /**
   * Initializes the Ledger client with authentication and HTTP timeouts.
   */
  public RestLedgerClient(@Value("${paylite.ledger.base-url}") String baseUrl,
      @Value("${paylite.ledger.service-token}") String serviceToken,
      @Value("${paylite.ledger.connect-timeout:3s}") Duration connectTimeout,
      @Value("${paylite.ledger.read-timeout:5s}") Duration readTimeout) {

    if (!isValidBaseUrl(baseUrl)) {
      throw new IllegalArgumentException("In real Ledger mode, set PAYLITE_LEDGER_BASE_URL "
          + "(paylite.ledger.base-url) to an absolute HTTP(S) URL with a host.");
    }

    if (serviceToken.isBlank()) {
      throw new IllegalArgumentException("Ledger service token is required.");
    }

    this.serviceToken = serviceToken;

    // Configure connection and response timeouts.
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(connectTimeout);
    factory.setReadTimeout(readTimeout);

    this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
  }

  // Validate before accepting payments. Never include a supplied URL in an error.
  private static boolean isValidBaseUrl(String value) {
    if (value == null || value.isBlank()) {
      return false;
    }

    try {
      URI uri = new URI(value);
      return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
          && uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null
          && uri.getRawFragment() == null && uri.getPort() != 0 && uri.getPort() <= 65535;
    } catch (URISyntaxException invalidUrl) {
      return false;
    }
  }

  /**
   * Records a payment capture in Ledger.
   */
  @Override
  public UUID capture(UUID paymentId, UUID merchantId, String currency, BigDecimal gross, BigDecimal fee,
      BigDecimal net) {

    LedgerRequest request = new LedgerRequest(merchantId, currency, gross, fee, net,
        "Payment capture: " + paymentId);

    return postTransaction("/api/v1/ledger/capture", "capture:" + paymentId, request);
  }

  /**
   * Records a payment refund in Ledger.
   */
  @Override
  public UUID refund(UUID refundId, UUID paymentId, UUID merchantId, String currency, BigDecimal gross,
      BigDecimal fee, BigDecimal net) {

    LedgerRequest request = new LedgerRequest(merchantId, currency, gross, fee, net,
        "Payment refund: " + paymentId);

    return postTransaction("/api/v1/ledger/refund", "refund:" + refundId, request);
  }

  // Sends the transaction and retrieves its Ledger reference.
  private UUID postTransaction(String endpoint, String idempotencyKey, LedgerRequest request) {
    String correlationId = MDC.get("correlationId");

    if (correlationId == null || !correlationId.matches("[A-Za-z0-9._-]{1,64}")) {
      correlationId = UUID.randomUUID().toString();
    }

    LOGGER.debug("Sending Ledger request: endpoint={}, correlationId={}", endpoint, correlationId);

    try {
      LedgerResponse response = restClient.post().uri(endpoint).contentType(MediaType.APPLICATION_JSON)
          .header("X-Internal-Token", serviceToken).header("Idempotency-Key", idempotencyKey)
          .header("X-Correlation-Id", correlationId).body(request).retrieve().body(LedgerResponse.class);

      if (response == null || response.transactionId() == null) {
        LOGGER.error("Invalid Ledger response: endpoint={}, correlationId={}", endpoint, correlationId);

        throw ledgerUnavailable();
      }

      LOGGER.debug("Ledger response received: endpoint={}, transactionId={}, correlationId={}",
          endpoint, response.transactionId(), correlationId);

      return response.transactionId();

    } catch (RestClientResponseException exception) {

      int status = exception.getStatusCode().value();

      if ("/api/v1/ledger/refund".equals(endpoint) && status == 422
          && isInsufficientBalance(exception, correlationId)) {

        LOGGER.debug("Ledger rejected refund due to insufficient balance: status={}, correlationId={}",
            status, correlationId);

        throw new PaymentException(HttpStatus.UNPROCESSABLE_ENTITY, "INSUFFICIENT_BALANCE",
            "Merchant balance is insufficient for this refund.");
      }

      LOGGER.error("Unexpected Ledger HTTP response: endpoint={}, status={}, correlationId={}",
          endpoint, status, correlationId);

      throw ledgerUnavailable();

    } catch (RestClientException exception) {

      LOGGER.error("Ledger communication failed: endpoint={}, errorType={}, correlationId={}",
          endpoint, exception.getClass().getSimpleName(), correlationId);

      throw ledgerUnavailable();
    }
  }

  // Recognizes only the definitive Ledger rejection defined by the contract.
  private boolean isInsufficientBalance(RestClientResponseException exception, String correlationId) {
    try {
      Map<?, ?> body = exception.getResponseBodyAs(Map.class);

      return body != null && "INSUFFICIENT_BALANCE".equals(body.get("code"));

    } catch (RuntimeException parsingException) {

      LOGGER.error("Unable to parse Ledger error response: errorType={}, correlationId={}",
          parsingException.getClass().getSimpleName(), correlationId);

      return false;
    }
  }

  // Returns a consistent error without exposing internal details.
  private PaymentException ledgerUnavailable() {
    return new PaymentException(HttpStatus.SERVICE_UNAVAILABLE, "LEDGER_UNAVAILABLE",
        "Ledger transaction could not be completed.");
  }
}