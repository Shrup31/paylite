package com.paylite.payments.repository;

import com.paylite.payments.entity.PaymentAttempt;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentAttemptRepository extends JpaRepository<PaymentAttempt, UUID> {

  // Retrieves the latest authorization attempt for a payment.
  Optional<PaymentAttempt> findFirstByPayment_IdOrderByCreatedAtDescIdDesc(UUID paymentId);
}