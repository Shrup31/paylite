package com.paylite.payments.repository;

import com.paylite.payments.entity.PaymentAttempt;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PaymentAttemptRepository
        extends JpaRepository<PaymentAttempt, UUID> {

    // Retrieves the latest authorization attempt for a payment.
    Optional<PaymentAttempt>
    findFirstByPayment_IdOrderByCreatedAtDescIdDesc(UUID paymentId);
}