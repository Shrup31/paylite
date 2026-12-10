package com.paylite.ledger.repository;

import com.paylite.ledger.entity.PostingReference;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PostingReferenceRepository extends JpaRepository<PostingReference, UUID> {
    Optional<PostingReference> findByReferenceId(String id);
}
