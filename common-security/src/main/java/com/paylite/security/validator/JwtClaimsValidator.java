
package com.paylite.security.validator;

import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public final class JwtClaimsValidator
        implements OAuth2TokenValidator<Jwt> {

    private static final Set<String> ROLES = Set.of(
            "PLATFORM_ADMIN",
            "MERCHANT_ADMIN",
            "MERCHANT_STAFF"
    );

    private static final OAuth2Error INVALID_TOKEN =
            new OAuth2Error(
                    "invalid_token",
                    "Invalid JWT claims",
                    null
            );

    private final String issuer;
    private final String audience;
    private final Clock clock;

    private final ObjectMapper objectMapper = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    public JwtClaimsValidator(
            String issuer,
            String audience,
            Clock clock
    ) {
        this.issuer = issuer;
        this.audience = audience;
        this.clock = clock;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        try {
            // Inspect the original payload after signature verification.
            String[] parts = jwt.getTokenValue().split("\\.", -1);

            if (parts.length != 3) {
                return failure();
            }

            byte[] payload = Base64.getUrlDecoder().decode(parts[1]);
            JsonNode claims = objectMapper.readTree(payload);

            if (claims == null || !claims.isObject()) {
                return failure();
            }

            if (!validIdentity(claims)
                    || !validPermissions(claims.get("permissions"))
                    || !validIssuer(claims.get("iss"))
                    || !validAudience(claims.get("aud"))
                    || !validTimestamps(claims)) {
                return failure();
            }

            return OAuth2TokenValidatorResult.success();

        } catch (Exception exception) {
            // Reject malformed tokens without exposing sensitive details.
            return failure();
        }
    }

    private boolean validIdentity(JsonNode claims) {
        if (!validUuid(claims.get("userId"))) {
            return false;
        }

        JsonNode role = claims.get("role");

        if (role == null
                || !role.isString()
                || !ROLES.contains(role.asString())) {
            return false;
        }

        JsonNode merchantId = claims.get("merchantId");

        // Platform administrators require an explicit null merchant ID.
        if ("PLATFORM_ADMIN".equals(role.asString())) {
            return merchantId != null && merchantId.isNull();
        }

        return validUuid(merchantId);
    }

    private boolean validUuid(JsonNode node) {
        if (node == null || !node.isString()) {
            return false;
        }

        String value = node.asString();

        try {
            // Require canonical lowercase UUIDs.
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private boolean validPermissions(JsonNode permissions) {
        if (permissions == null || !permissions.isArray()) {
            return false;
        }

        Set<String> uniquePermissions = new HashSet<>();

        for (JsonNode permission : permissions) {
            if (!permission.isString()) {
                return false;
            }

            String value = permission.asString();

            if (value.isBlank()
                    || value.length() > 50
                    || !value.equals(value.strip())
                    || value.chars().anyMatch(Character::isISOControl)
                    || !uniquePermissions.add(value)) {
                return false;
            }
        }

        return true;
    }

    private boolean validIssuer(JsonNode node) {
        return node != null
                && node.isString()
                && issuer.equals(node.asString());
    }

    private boolean validAudience(JsonNode node) {
        if (node == null || !node.isArray()) {
            return false;
        }

        boolean matched = false;

        for (JsonNode item : node) {
            if (!item.isString() || item.asString().isBlank()) {
                return false;
            }

            if (audience.equals(item.asString())) {
                matched = true;
            }
        }

        return matched;
    }

    private boolean validTimestamps(JsonNode claims) {
        JsonNode issuedAt = claims.get("iat");
        JsonNode expiresAt = claims.get("exp");
        JsonNode notBefore = claims.get("nbf");

        if (!validEpochSeconds(issuedAt)
                || !validEpochSeconds(expiresAt)) {
            return false;
        }

        long now = clock.instant().getEpochSecond();
        long issued = issuedAt.asLong();
        long expires = expiresAt.asLong();

        // Enforce token validity without clock-skew tolerance.
        if (issued > now || expires <= now || expires <= issued) {
            return false;
        }

        return notBefore == null
                || (validEpochSeconds(notBefore)
                && notBefore.asLong() <= now);
    }

    private boolean validEpochSeconds(JsonNode node) {
        return node != null
                && node.isIntegralNumber()
                && node.canConvertToLong()
                && node.asLong() >= 0;
    }

    private OAuth2TokenValidatorResult failure() {
        return OAuth2TokenValidatorResult.failure(INVALID_TOKEN);
    }
}
