package com.paylite.merchantaccess.repository;

import com.paylite.merchantaccess.entity.RefreshToken;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface RefreshTokenRepository
        extends JpaRepository<RefreshToken, UUID> {


    Optional<RefreshToken> findByTokenHash(
            String tokenHash
    );

    interface SessionCandidate extends UserRepository.AuthCandidate {
        UUID getTokenId();
    }

    @Query("""
            SELECT t.id AS tokenId, u.id AS userId, m.id AS merchantId
            FROM RefreshToken t
            JOIN t.user u
            LEFT JOIN u.merchant m
            WHERE t.tokenHash = :tokenHash
            """)
    Optional<SessionCandidate> findSessionCandidate(@Param("tokenHash") String tokenHash);


    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT t
            FROM RefreshToken t
            WHERE t.id = :id
            """)
    Optional<RefreshToken> findByIdForUpdate(
            @Param("id") UUID id
    );


    @Modifying(flushAutomatically = true)
    @Query("""
            UPDATE RefreshToken t
            SET t.revokedAt = :revokedAt
            WHERE t.id = :tokenId
              AND t.revokedAt IS NULL
              AND t.expiresAt > :revokedAt
            """)
    int revokeIfActive(

            @Param("tokenId") UUID tokenId,

            @Param("revokedAt") Instant revokedAt
    );


    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE RefreshToken t
            SET t.revokedAt = CASE WHEN t.issuedAt > :revokedAt THEN t.issuedAt ELSE :revokedAt END
            WHERE t.sessionId = :sessionId
              AND t.revokedAt IS NULL
            """)
    int revokeAllBySessionId(

            @Param("sessionId") UUID sessionId,

            @Param("revokedAt") Instant revokedAt
    );


    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE RefreshToken t
            SET t.revokedAt = CASE WHEN t.issuedAt > :revokedAt THEN t.issuedAt ELSE :revokedAt END
            WHERE t.user.id = :userId
              AND t.revokedAt IS NULL
            """)
    int revokeAllByUserId(

            @Param("userId") UUID userId,

            @Param("revokedAt") Instant revokedAt
    );


    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE RefreshToken t
            SET t.revokedAt = CASE WHEN t.issuedAt > :revokedAt THEN t.issuedAt ELSE :revokedAt END
            WHERE t.user.id IN (
                SELECT u.id
                FROM User u
                WHERE u.merchant.id = :merchantId
            )
            AND t.revokedAt IS NULL
            """)
    int revokeAllByMerchantId(

            @Param("merchantId") UUID merchantId,

            @Param("revokedAt") Instant revokedAt
    );
}
