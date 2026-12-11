package com.paylite.merchantaccess.repository;

import com.paylite.merchantaccess.entity.User;
import com.paylite.merchantaccess.enums.RoleType;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface UserRepository
        extends JpaRepository<User, UUID> {


    Optional<User> findByEmail(String email);


    boolean existsByEmail(String email);


    boolean existsByEmailAndIdNot(
            String email,
            UUID userId
    );


    boolean existsByRoleName(RoleType roleName);


    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT u
            FROM User u
            WHERE u.id = :id
            """)
    Optional<User> findByIdForUpdate(
            @Param("id") UUID id
    );


    @Query("""
            SELECT u
            FROM User u
            WHERE u.id = :userId
              AND u.merchant.id = :merchantId
            """)
    Optional<User> findByIdAndMerchantId(

            @Param("userId") UUID userId,

            @Param("merchantId") UUID merchantId
    );


    @Query("""
            SELECT COUNT(u)
            FROM User u
            WHERE u.merchant.id = :merchantId
              AND u.role.name = :role
              AND u.enabled = true
            """)
    long countEnabledUsersByRole(

            @Param("merchantId") UUID merchantId,

            @Param("role") RoleType role
    );


    default long countEnabledAdmins(UUID merchantId) {

        return countEnabledUsersByRole(
                merchantId,
                RoleType.MERCHANT_ADMIN
        );
    }


    @Query("""
            SELECT u
            FROM User u
            WHERE u.merchant.id = :merchantId
              AND (:role IS NULL OR u.role.name = :role)
              AND (:enabled IS NULL OR u.enabled = :enabled)
            """)
    Page<User> findMerchantUsers(

            @Param("merchantId") UUID merchantId,

            @Param("role") RoleType role,

            @Param("enabled") Boolean enabled,

            Pageable pageable
    );
}