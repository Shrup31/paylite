package com.paylite.payments.repository;

import com.paylite.payments.entity.Payment;
import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends
        JpaRepository<Payment, UUID>,
        JpaSpecificationExecutor<Payment> {

    // Retrieve a payment belonging to the merchant.
    Optional<Payment> findByIdAndMerchantId(
            UUID id,
            UUID merchantId
    );

    // Lock a merchant-owned payment during status updates.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT p FROM Payment p
            WHERE p.id = :id
            AND p.merchantId = :merchantId
            """)
    Optional<Payment> findByIdAndMerchantIdForUpdate(
            @Param("id") UUID id,
            @Param("merchantId") UUID merchantId
    );

    // Retained until existing callers are verified.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payment p WHERE p.id = :id")
    Optional<Payment> findByIdForUpdate(
            @Param("id") UUID id
    );
}