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

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserRepository
        extends JpaRepository<User, UUID> {


    Optional<User> findByEmail(String email);

    interface AuthCandidate {
        UUID getUserId();
        UUID getMerchantId();
    }

    @Query("""
            SELECT u.id AS userId, m.id AS merchantId
            FROM User u
            LEFT JOIN u.merchant m
            WHERE u.email = :email
            """)
    Optional<AuthCandidate> findAuthCandidateByEmail(@Param("email") String email);

    @Query("""
            SELECT u.id AS userId, m.id AS merchantId
            FROM User u
            LEFT JOIN u.merchant m
            WHERE u.id = :id
            """)
    Optional<AuthCandidate> findAuthCandidateById(@Param("id") UUID id);

    @Query("SELECT u.id FROM User u WHERE u.merchant.id = :merchantId ORDER BY u.id")
    List<UUID> findIdsByMerchantId(@Param("merchantId") UUID merchantId);

    @Query("""
            SELECT u.id FROM User u
            WHERE u.merchant.id = :merchantId AND u.id IN :ids
            ORDER BY u.id
            """)
    List<UUID> findScopedIdsInLockOrder(@Param("merchantId") UUID merchantId,
                                       @Param("ids") Collection<UUID> ids);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.merchant.id = :merchantId AND u.id = :id")
    Optional<User> findScopedUserForUpdate(@Param("merchantId") UUID merchantId, @Param("id") UUID id);

    long countByMerchantId(UUID merchantId);

    @Query("""
            SELECT u.id FROM User u LEFT JOIN u.merchant m
            WHERE u.id = :actorId OR m.id = :merchantId
            ORDER BY u.id
            """)
    List<UUID> findIdsForMerchantSuspension(@Param("merchantId") UUID merchantId,
                                           @Param("actorId") UUID actorId);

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
