package com.paylite.ledger.repository;

import com.paylite.ledger.entity.JournalTransaction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface JournalTransactionRepository extends JpaRepository<JournalTransaction, UUID> {
    boolean existsByReversalOfId(UUID id);
}
