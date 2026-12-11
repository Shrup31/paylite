package com.paylite.ledger.security;

import org.springframework.security.oauth2.jwt.Jwt;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public record CurrentUser(UUID userId, UUID merchantId, String role, Set<String> permissions) {
    public static CurrentUser from(Jwt jwt) {
        String m = jwt.getClaimAsString("merchantId");
        String userIdClaim = jwt.getClaimAsString("userId");
        UUID userId = parseUuidOrNull(userIdClaim != null ? userIdClaim : jwt.getSubject());
        List<String> p = jwt.getClaimAsStringList("permissions");
        return new CurrentUser(userId, m == null ? null : UUID.fromString(m), jwt.getClaimAsString("role"), p == null ? Set.of() : new HashSet<>(p));
    }

    private static UUID parseUuidOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public boolean isPlatformAdmin() {
        return "PLATFORM_ADMIN".equals(role);
    }

    public boolean ownsMerchant(UUID id) {
        return id != null && id.equals(merchantId);
    }
}
