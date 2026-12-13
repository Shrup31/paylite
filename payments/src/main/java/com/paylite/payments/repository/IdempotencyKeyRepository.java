
package com.paylite.payments.repository;

import com.paylite.payments.entity.IdempotencyKey;
import com.paylite.payments.entity.IdempotencyOperation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface IdempotencyKeyRepository
        extends JpaRepository<IdempotencyKey, UUID> {

    // Find an existing operation belonging to the merchant.
    Optional<IdempotencyKey> findByMerchantIdAndKeyAndOperation(
            UUID merchantId,
            String key,
            IdempotencyOperation operation
    );
}
