package com.paylite.ledger.security;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSObject;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Clock;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Runs only after Nimbus has verified the RS256 signature with the trusted key. */
public final class LedgerJwtClaimsValidator implements OAuth2TokenValidator<Jwt> {
    private static final Set<String> ALLOWED_ROLES = Set.of("PLATFORM_ADMIN", "MERCHANT_ADMIN", "MERCHANT_STAFF");
    private static final OAuth2Error INVALID = new OAuth2Error("invalid_token", "Invalid JWT claims", null);
    private final String issuer;
    private final String audience;
    private final Clock clock;
    private final ObjectMapper rawJson = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    public LedgerJwtClaimsValidator(String issuer, String audience, Clock clock) {
        this.issuer = issuer;
        this.audience = audience;
        this.clock = clock;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt verifiedJwt) {
        try {
            // Read the original signed JSON, rather than Nimbus's coerced claim map:
            // missing merchantId must not be confused with explicit JSON null.
            JsonNode claims = rawJson.readTree(JWSObject.parse(verifiedJwt.getTokenValue()).getPayload().toBytes());
            if (valid(claims)) {
                return OAuth2TokenValidatorResult.success();
            }
        } catch (Exception ignored) {
            // Do not expose the token, parser details or claims in error responses.
        }
        return OAuth2TokenValidatorResult.failure(INVALID);
    }

    private boolean valid(JsonNode c) {
        if (c == null || !c.isObject() || !canonicalUuid(c.path("userId"))
                || !issuer.equals(c.path("iss").textValue())
                || !validAudience(c.path("aud"))) return false;
        String role = c.path("role").textValue();
        if (role == null || !ALLOWED_ROLES.contains(role)) return false;
        JsonNode merchant = c.path("merchantId");
        if ("PLATFORM_ADMIN".equals(role)) {
            if (!merchant.isNull()) return false;
        } else if (!canonicalUuid(merchant)) return false;

        JsonNode permissions = c.path("permissions");
        if (!permissions.isArray()) return false;
        Set<String> grants = new HashSet<>();
        for (JsonNode p : permissions) {
            String value = p.textValue();
            // Spring Security reserves ROLE_ authorities for the validated role claim.
            if (value == null || value.startsWith("ROLE_") || value.isBlank() || value.length() > 50 || !value.equals(value.strip())
                    || value.codePoints().anyMatch(Character::isISOControl) || !grants.add(value)) return false;
        }
        // Posting is platform-admin only; reject reserved posting grants in merchant tokens.
        if (grants.contains("LEDGER_POST") && !"PLATFORM_ADMIN".equals(role)) return false;

        JsonNode iat = c.path("iat"), exp = c.path("exp"), nbf = c.path("nbf");
        if (!numericDate(iat) || !numericDate(exp) || (!nbf.isMissingNode() && !numericDate(nbf))) return false;
        long now = clock.instant().getEpochSecond();
        return iat.longValue() <= now && exp.longValue() > now && exp.longValue() > iat.longValue()
                && (nbf.isMissingNode() || nbf.longValue() <= now);
    }

    private boolean validAudience(JsonNode a) {
        if (!a.isArray()) return false;
        boolean matched = false;
        for (JsonNode value : a) {
            if (!value.isTextual() || value.textValue().isBlank()) return false;
            matched |= audience.equals(value.textValue());
        }
        return matched;
    }

    private static boolean canonicalUuid(JsonNode n) {
        String value = n.textValue();
        if (value == null || value.length() != 36) return false;
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean numericDate(JsonNode n) {
        return n.isIntegralNumber() && n.canConvertToLong() && n.longValue() >= 0;
    }
}
