
package com.paylite.payments.service;

import com.paylite.payments.entity.IdempotencyKey;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.repository.IdempotencyKeyRepository;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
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

    // Retrieve the original response for the authenticated merchant.
    public <T> Optional<T> findExistingResponse(
            UUID merchantId,
            String key,
            IdempotencyOperation operation,
            String requestFingerprint,
            Class<T> responseType
    ) {
        validateKey(key);

        Optional<IdempotencyKey> existingRecord =
                repository.findByMerchantIdAndKeyAndOperation(
                        merchantId, key, operation
                );

        if (existingRecord.isEmpty()) {
            return Optional.empty();
        }

        IdempotencyKey record = existingRecord.get();

        // Prevent reuse of the same key for a different request.
        if (!Objects.equals(
                record.getRequestFingerprint(),
                requestFingerprint
        )) {
            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "IDEMPOTENCY_CONFLICT",
                    "The key was already used for a different request."
            );
        }

        T response = objectMapper.readValue(
                record.getResponseBody(),
                responseType
        );

        return Optional.of(response);
    }

    // Store the original response for future requests.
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

        IdempotencyKey record = new IdempotencyKey(
                key,
                operation,
                payment,
                requestFingerprint,
                responseBody,
                httpStatus,
                Instant.now(clock)
        );

        repository.saveAndFlush(record);
    }

    // Validate the supplied idempotency key.
    private void validateKey(String key) {

        if (key == null || key.isBlank()
                || key.length() > 255) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency key must contain 1 to 255 characters."
            );
        }
    }
}
