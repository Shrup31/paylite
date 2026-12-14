package com.paylite.merchantaccess.service;

import com.paylite.merchantaccess.entity.User;
import com.paylite.merchantaccess.repository.MerchantRepository;
import com.paylite.merchantaccess.repository.UserRepository;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Component
class AuthenticationLocks {

    private final MerchantRepository merchants;
    private final UserRepository users;

    AuthenticationLocks(MerchantRepository merchants, UserRepository users) {
        this.merchants = merchants;
        this.users = users;
    }

    Optional<User> lockIdentity(UserRepository.AuthCandidate candidate) {
        UUID merchantId = candidate.getMerchantId();
        if (merchantId != null && merchants.findByIdForUpdate(merchantId).isEmpty()) {
            return Optional.empty();
        }
        return users.findByIdForUpdate(candidate.getUserId())
                .filter(user -> Objects.equals(merchantId(user), merchantId));
    }

    boolean lockMerchantUsers(UUID merchantId) {
        if (merchants.findByIdForUpdate(merchantId).isEmpty()) {
            return false;
        }
        for (UUID userId : users.findIdsByMerchantId(merchantId)) {
            users.findByIdForUpdate(userId);
        }
        return true;
    }

    // The caller already owns the merchant lock. Foreign or missing identities are omitted.
    Map<UUID, User> lockScopedUsers(UUID merchantId, Collection<UUID> ids) {
        Map<UUID, User> locked = new HashMap<>();
        for (UUID id : users.findScopedIdsInLockOrder(merchantId, ids)) {
            users.findScopedUserForUpdate(merchantId, id).ifPresent(user -> locked.put(id, user));
        }
        return locked;
    }

    // The caller already owns the merchant lock. Include the actor in the same user lock order.
    Optional<User> lockSuspensionUsers(UUID merchantId, UUID actorId) {
        Optional<User> actor = Optional.empty();
        for (UUID userId : users.findIdsForMerchantSuspension(merchantId, actorId)) {
            Optional<User> user = users.findByIdForUpdate(userId);
            if (userId.equals(actorId)) {
                actor = user;
            }
        }
        return actor;
    }

    static UUID merchantId(User user) {
        return user.getMerchant() == null ? null : user.getMerchant().getId();
    }
}
