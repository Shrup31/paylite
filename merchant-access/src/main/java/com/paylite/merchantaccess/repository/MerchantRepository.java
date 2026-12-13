package com.paylite.merchantaccess.repository;

import com.paylite.merchantaccess.entity.Merchant;
import com.paylite.merchantaccess.enums.MerchantStatus;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface MerchantRepository
        extends JpaRepository<Merchant, UUID> {


    Optional<Merchant> findByEmail(String email);


    boolean existsByEmail(String email);


    Page<Merchant> findByStatus(
            MerchantStatus status,
            Pageable pageable
    );


    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT m
            FROM Merchant m
            WHERE m.id = :id
            """)
    Optional<Merchant> findByIdForUpdate(
            @Param("id") UUID id
    );
}