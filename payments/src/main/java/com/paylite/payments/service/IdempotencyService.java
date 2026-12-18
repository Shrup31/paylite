package com.paylite.payments.service;

import com.paylite.payments.entity.IdempotencyKey;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.entity.IdempotencyStatus;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.repository.IdempotencyKeyRepository;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
public class IdempotencyService {

  private static final Logger LOGGER = LoggerFactory.getLogger(IdempotencyService.class);

  private final IdempotencyKeyRepository repository;
  private final ObjectMapper objectMapper;

  /**
   * Initializes the dependencies required for idempotency management.
   */
  public IdempotencyService(IdempotencyKeyRepository repository, ObjectMapper objectMapper) {
    this.repository = repository;
    this.objectMapper = objectMapper;
  }

  /**
   * Retrieves an operation and validates its request fingerprint.
   */
  public Optional<IdempotencyKey> findOperation(UUID merchantId, String key, IdempotencyOperation operation,
      String requestFingerprint) {
    validateKey(key);

    Optional<IdempotencyKey> existingRecord = repository.findByMerchantIdAndKeyAndOperation(merchantId, key,
        operation);

    existingRecord.ifPresent(idempotencyRecord -> {
      if (!Objects.equals(idempotencyRecord.getRequestFingerprint(), requestFingerprint)) {

        LOGGER.debug("Idempotency request mismatch: merchantId={}, operation={}", merchantId, operation);

        throw new PaymentException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
            "The key was already used for a different request.");
      }
    });

    return existingRecord;
  }

  /**
   * Returns the original response of a completed operation.
   */
  public <T> Optional<T> findExistingResponse(UUID merchantId, String key, IdempotencyOperation operation,
      String requestFingerprint, Class<T> responseType) {
    return findOperation(merchantId, key, operation, requestFingerprint).filter(IdempotencyKey::isCompleted)
        .map(idempotencyRecord -> {

          // Replay a definitive Ledger refund rejection.
          if (operation == IdempotencyOperation.REFUND && Integer.valueOf(422)
              .equals(idempotencyRecord.getHttpStatus())) {

            LOGGER.debug("Replaying stored refund rejection: merchantId={}", merchantId);

            var error = objectMapper.readTree(idempotencyRecord.getResponseBody());

            throw new PaymentException(HttpStatus.UNPROCESSABLE_ENTITY, error.path("code")
                .asText(), error.path("detail").asText());
          }

          LOGGER.debug("Replaying completed idempotent response: merchantId={}, operation={}", merchantId, operation);

          // Deserialize the stored response into the requested type.
          return objectMapper.readValue(idempotencyRecord.getResponseBody(), responseType);
        });
  }

  /**
   * Reserves an idempotency key before external processing.
   */
  public IdempotencyKey reserveOperation(String key, IdempotencyOperation operation, Payment payment,
      String requestFingerprint) {
    validateKey(key);

    Optional<IdempotencyKey> existingRecord = findOperation(payment.getMerchantId(), key, operation,
        requestFingerprint);

    if (existingRecord.isPresent()) {
      LOGGER.debug("Reusing idempotency reservation: paymentId={}, operation={}", payment.getId(), operation);

      return existingRecord.get();
    }

    IdempotencyKey idempotencyRecord = new IdempotencyKey(key, operation, payment, requestFingerprint,
        Instant.now());

    IdempotencyKey savedRecord = persistNewRecord(idempotencyRecord);

    LOGGER.debug("Idempotency reservation flushed: paymentId={}, operation={}", payment.getId(), operation);

    return savedRecord;
  }

  /**
   * Retrieves pending operations associated with a payment.
   */
  public List<IdempotencyKey> findPendingOperations(UUID paymentId, IdempotencyOperation operation) {
    return repository.findByPayment_IdAndOperationAndStatus(paymentId, operation, IdempotencyStatus.PENDING);
  }

  /**
   * Completes a reserved operation with its final response.
   */
  public void completeOperation(IdempotencyKey idempotencyRecord, Object response, int httpStatus) {
    String responseBody = objectMapper.writeValueAsString(response);

    idempotencyRecord.complete(responseBody, httpStatus);

    repository.saveAndFlush(idempotencyRecord);

    LOGGER.debug("Idempotency completion flushed: httpStatus={}", httpStatus);
  }

  /**
   * Persists a definitive refund rejection for subsequent replay.
   */
  public void completeRefundRejection(IdempotencyKey operation, PaymentException exception) {
    completeOperation(operation, Map.of("code", exception.getCode(), "detail", exception.getMessage()),
        exception.getStatus()
            .value());
  }

  /**
   * Stores a completed response for existing payment workflows.
   */
  public void saveResponse(String key, IdempotencyOperation operation, Payment payment, String requestFingerprint,
      Object response, int httpStatus) {
    validateKey(key);

    String responseBody = objectMapper.writeValueAsString(response);

    IdempotencyKey idempotencyRecord = new IdempotencyKey(key, operation, payment, requestFingerprint,
        responseBody, httpStatus, Instant.now());

    persistNewRecord(idempotencyRecord);

    LOGGER.debug("Idempotent response flushed: paymentId={}, operation={}, httpStatus={}",
        payment.getId(), operation, httpStatus);
  }

  // Maps only the merchant-scoped idempotency constraint violation.
  private IdempotencyKey persistNewRecord(IdempotencyKey idempotencyRecord) {
    try {
      return repository.saveAndFlush(idempotencyRecord);

    } catch (DataIntegrityViolationException exception) {

      for (Throwable cause = exception; cause != null; cause = cause.getCause()) {

        if (cause instanceof org.hibernate.exception.ConstraintViolationException violation) {

          String name = violation.getConstraintName();

          if (name != null && name.toLowerCase(Locale.ROOT)
              .contains("uk_idempotency_merchant_key_operation")) {

            LOGGER.debug("Merchant-scoped idempotency constraint conflict detected");

            throw new PaymentException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                "The key was already used for a different request.");
          }
        }
      }

      throw exception;
    }
  }

  // Validates the supplied idempotency key.
  private void validateKey(String key) {
    if (key == null || key.isBlank() || key.length() > 255) {
      throw new PaymentException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY",
          "Idempotency key must contain 1 to 255 characters.");
    }
  }
}