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


 //Stores and retrieves original idempotent responses.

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


    // Retrieves the original response for an operation.
    //Generic type, allowing different response DTOs
    public <T> Optional<T> findExistingResponse(
            String key,
            IdempotencyOperation operation,
            String requestFingerprint,
            //Tells Jackson which java class to reconstruct
            Class<T> responseType
    ) {
        validateKey(key);

        return repository.findByKeyAndOperation(key, operation)
                .map(record -> {
                    //Safely compares two values, including null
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

                    return objectMapper.readValue(
                            record.getResponseBody(),
                            responseType
                    );
                });
    }


     // Stores the original response for future requests.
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


    //Validates the supplied idempotency key.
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