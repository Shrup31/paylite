package com.paylite.invoices.repository;

import com.paylite.invoices.domain.PaymentLink;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PaymentLinkRepository extends JpaRepository<PaymentLink, UUID> {

    Optional<PaymentLink> findByTokenHash(String tokenHash);
}
