package com.paylite.merchantaccess.service;

import com.paylite.merchantaccess.repository.RefreshTokenRepository;
import com.paylite.merchantaccess.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Service
public class RefreshSessionRevocation {

    private final UserRepository users;
    private final RefreshTokenRepository tokens;
    private final AuthenticationLocks locks;
    private final Clock clock;

    public RefreshSessionRevocation(UserRepository users, RefreshTokenRepository tokens,
                                    AuthenticationLocks locks, Clock clock) {
        this.users = users;
        this.tokens = tokens;
        this.locks = locks;
        this.clock = clock;
    }

    /**
     * When part of a larger action, acquire merchant and user locks in the same order before editing.
     * The bulk update flushes pending writes and clears the persistence context.
     */
    @Transactional
    public int revokeForUser(UUID userId) {
        boolean locked = users.findAuthCandidateById(userId).flatMap(locks::lockIdentity).isPresent();
        return locked ? revokeForLockedUser(userId, clock.instant()) : 0;
    }

    /**
     * Acquire the merchant lock before user locks, in stable ID order.
     * The bulk update flushes pending writes and clears the persistence context.
     */
    @Transactional
    public int revokeForMerchant(UUID merchantId) {
        return locks.lockMerchantUsers(merchantId) ? revokeForLockedMerchant(merchantId, clock.instant()) : 0;
    }

    // The surrounding transaction already holds the merchant and affected user locks.
    int revokeForLockedMerchant(UUID merchantId, Instant now) {
        return tokens.revokeAllByMerchantId(merchantId, now);
    }

    // The surrounding transaction already holds the merchant and affected user locks.
    int revokeForLockedUser(UUID userId, Instant now) {
        return tokens.revokeAllByUserId(userId, now);
    }
}
