package com.paylite.payments.repository;

import com.paylite.payments.entity.IdempotencyKey;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.entity.IdempotencyStatus;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface IdempotencyKeyRepository
        extends JpaRepository<IdempotencyKey, UUID> {

    // Retrieves an operation within the merchant's scope.
    Optional<IdempotencyKey> findByMerchantIdAndKeyAndOperation(
            UUID merchantId,
            String key,
            IdempotencyOperation operation
    );

    // Retrieves pending operations associated with a payment.
    List<IdempotencyKey> findByPayment_IdAndOperationAndStatus(
            UUID paymentId,
            IdempotencyOperation operation,
            IdempotencyStatus status
    );
}