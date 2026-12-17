package com.paylite.payments.repository;

import java.util.UUID;
import java.util.Optional;
import com.paylite.payments.entity.PaymentAttempt;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentAttemptRepository extends JpaRepository<PaymentAttempt, UUID> {

    // Retrieves the latest authorization attempt for a payment.
    Optional<PaymentAttempt> findFirstByPayment_IdOrderByCreatedAtDescIdDesc(UUID paymentId);
}