package com.paylite.payments.service;

import com.paylite.payments.entity.IdempotencyKey;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.entity.IdempotencyStatus;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.repository.IdempotencyKeyRepository;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
public class IdempotencyService {

    private final IdempotencyKeyRepository repository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public IdempotencyService(
            IdempotencyKeyRepository repository,
            ObjectMapper objectMapper,
            Clock clock
    ) {
        this.repository = repository;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    // Retrieves an operation and validates its request fingerprint.
    public Optional<IdempotencyKey> findOperation(
            UUID merchantId,
            String key,
            IdempotencyOperation operation,
            String requestFingerprint
    ) {
        validateKey(key);

        Optional<IdempotencyKey> existingRecord =
                repository.findByMerchantIdAndKeyAndOperation(
                        merchantId,
                        key,
                        operation
                );

        existingRecord.ifPresent(idempotencyRecord -> {
            if (!Objects.equals(
                    idempotencyRecord.getRequestFingerprint(),
                    requestFingerprint
            )) {
                throw new PaymentException(
                        HttpStatus.CONFLICT,
                        "IDEMPOTENCY_CONFLICT",
                        "The key was already used for a different request."
                );
            }
        });

        return existingRecord;
    }

    // Returns the original response of a completed operation.
    public <T> Optional<T> findExistingResponse(
            UUID merchantId,
            String key,
            IdempotencyOperation operation,
            String requestFingerprint,
            Class<T> responseType
    ) {
        return findOperation(
                merchantId,
                key,
                operation,
                requestFingerprint
        )
                .filter(IdempotencyKey::isCompleted)//method ref
                .map(idempotencyRecord -> {
                    //Refund rejected by the ledger
                    if (operation == IdempotencyOperation.REFUND
                            && Integer.valueOf(422).equals(
                            idempotencyRecord.getHttpStatus()
                    )) {

                        var error = objectMapper.readTree(
                                idempotencyRecord.getResponseBody()
                        );

                        throw new PaymentException(
                                HttpStatus.UNPROCESSABLE_ENTITY,
                                error.path("code").asText(),
                                error.path("detail").asText()
                        );
                    }
                    //json to response type
                    //Serialization
                    return objectMapper.readValue(
                            idempotencyRecord.getResponseBody(),
                            responseType
                    );
                });
    }

    // Reserves an idempotency key before external processing.
    public IdempotencyKey reserveOperation(
            String key,
            IdempotencyOperation operation,
            Payment payment,
            String requestFingerprint
    ) {
        validateKey(key);

        Optional<IdempotencyKey> existingRecord =
                findOperation(
                        payment.getMerchantId(),
                        key,
                        operation,
                        requestFingerprint
                );

        if (existingRecord.isPresent()) {
            return existingRecord.get();
        }

        IdempotencyKey idempotencyRecord = new IdempotencyKey(
                key,
                operation,
                payment,
                requestFingerprint,
                Instant.now(clock)
        );

        return persistNewRecord(idempotencyRecord);
    }

    // Retrieves pending operations associated with a payment.
    public List<IdempotencyKey> findPendingOperations(
            UUID paymentId,
            IdempotencyOperation operation
    ) {
        return repository.findByPayment_IdAndOperationAndStatus(
                paymentId,
                operation,
                IdempotencyStatus.PENDING
        );
    }

    // Completes a reserved operation with its final response.
    public void completeOperation(
            IdempotencyKey idempotencyRecord,
            Object response,
            int httpStatus
    ) {
        String responseBody =
                objectMapper.writeValueAsString(response);

        idempotencyRecord.complete(responseBody, httpStatus);

        repository.saveAndFlush(idempotencyRecord);
    }

    // Persists a definitive refund rejection for subsequent replay.
    public void completeRefundRejection(
            IdempotencyKey operation,
            PaymentException exception
    ) {
        completeOperation(
                operation,
                Map.of(
                        "code", exception.getCode(),
                        "detail", exception.getMessage()
                ),
                exception.getStatus().value()
        );
    }

    // Stores a completed response for existing payment workflows.
    public void saveResponse(
            String key,
            IdempotencyOperation operation,
            Payment payment,
            String requestFingerprint,
            Object response,
            int httpStatus
    ) {
        validateKey(key);

        String responseBody =
                objectMapper.writeValueAsString(response);

        IdempotencyKey idempotencyRecord = new IdempotencyKey(
                key,
                operation,
                payment,
                requestFingerprint,
                responseBody,
                httpStatus,
                Instant.now(clock)
        );

        persistNewRecord(idempotencyRecord);
    }

    // Maps only the merchant-scoped idempotency constraint violation.
    private IdempotencyKey persistNewRecord(
            IdempotencyKey idempotencyRecord
    ) {
        try {
            return repository.saveAndFlush(idempotencyRecord);

        } catch (DataIntegrityViolationException exception) {

            for (Throwable cause = exception;
                 cause != null;
                 cause = cause.getCause()) {

                if (cause instanceof
                        org.hibernate.exception.ConstraintViolationException violation) {

                    String name = violation.getConstraintName();

                    if (name != null
                            && name.toLowerCase(Locale.ROOT)
                            .contains("uk_idempotency_merchant_key_operation")) {

                        throw new PaymentException(
                                HttpStatus.CONFLICT,
                                "IDEMPOTENCY_CONFLICT",
                                "The key was already used for a different request."
                        );
                    }
                }
            }

            throw exception;
        }
    }

    // Validates the supplied idempotency key.
    private void validateKey(String key) {

        if (key == null
                || key.isBlank()
                || key.length() > 255) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency key must contain 1 to 255 characters."
            );
        }
    }
}