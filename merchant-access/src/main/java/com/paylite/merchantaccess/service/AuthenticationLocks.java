package com.paylite.merchantaccess.service;

import com.paylite.merchantaccess.entity.User;
import com.paylite.merchantaccess.repository.MerchantRepository;
import com.paylite.merchantaccess.repository.UserRepository;
import org.springframework.stereotype.Component;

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

    static UUID merchantId(User user) {
        return user.getMerchant() == null ? null : user.getMerchant().getId();
    }
}
