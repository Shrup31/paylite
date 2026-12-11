package com.paylite.merchantaccess.security;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.paylite.merchantaccess.enums.RoleType;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.io.IOException;
import java.security.interfaces.RSAPrivateKey;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public final class AccessTokens {

    private static final JWSHeader HEADER = new JWSHeader.Builder(JWSAlgorithm.RS256)
            .type(JOSEObjectType.JWT).build();

    private final RSASSASigner signer;
    private final TokenProperties properties;
    private final ObjectMapper json;
    private final ObjectReader wireReader;

    public AccessTokens(RSAPrivateKey key, TokenProperties properties, ObjectMapper json) {
        this.signer = new RSASSASigner(key);
        this.properties = properties;
        this.json = json;
        this.wireReader = json.reader().with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    public String issue(UUID userId, UUID merchantId, RoleType role, Collection<String> permissions,
                        Instant issuedAt, Instant expiresAt) {
        // Building the JSON payload explicitly preserves both null and single-entry arrays.
        var claims = json.createObjectNode();
        claims.put("userId", userId.toString());
        if (merchantId == null) {
            claims.putNull("merchantId");
        } else {
            claims.put("merchantId", merchantId.toString());
        }
        claims.put("role", role.name());
        var grants = claims.putArray("permissions");
        permissions.stream().distinct().sorted().forEach(grants::add);
        claims.put("iss", properties.issuer());
        claims.putArray("aud").add(properties.audience());
        claims.put("iat", issuedAt.getEpochSecond());
        claims.put("exp", expiresAt.getEpochSecond());

        try {
            var jwt = new JWSObject(HEADER, new Payload(json.writeValueAsBytes(claims)));
            jwt.sign(signer);
            return jwt.serialize();
        } catch (IOException | JOSEException e) {
            throw new IllegalStateException("Access token issuance failed");
        }
    }

    OAuth2TokenValidatorResult validate(Jwt verifiedJwt, Clock clock) {
        try {
            // Nimbus has verified the signature. Check original JSON before claim coercion can hide invalid types.
            JsonNode claims = wireReader.readTree(JWSObject.parse(verifiedJwt.getTokenValue()).getPayload().toBytes());
            if (validClaims(claims, clock.instant())) {
                return OAuth2TokenValidatorResult.success();
            }
        } catch (IOException | ParseException | IllegalArgumentException e) {
            // The security entry point writes a generic failure.
        }
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
    }

    private boolean validClaims(JsonNode claims, Instant now) {
        JsonNode audience = claims.path("aud");
        JsonNode merchant = claims.path("merchantId");
        JsonNode notBefore = claims.path("nbf");
        String roleName = claims.path("role").textValue();
        if (roleName == null || !validUuid(claims.path("userId"))
                || !properties.issuer().equals(claims.path("iss").textValue())
                || !validAudience(audience) || !validPermissions(claims.path("permissions"))
                || !numericDate(claims.path("iat")) || !numericDate(claims.path("exp"))
                || (!notBefore.isMissingNode() && !numericDate(notBefore))) {
            return false;
        }

        RoleType role = RoleType.valueOf(roleName);
        if (role == RoleType.PLATFORM_ADMIN ? !merchant.isNull() : !validUuid(merchant)) {
            return false;
        }

        long iat = claims.path("iat").longValue();
        long exp = claims.path("exp").longValue();
        long nowSeconds = now.getEpochSecond();
        return iat <= nowSeconds && exp > nowSeconds && exp > iat
                && (notBefore.isMissingNode() || notBefore.longValue() <= nowSeconds);
    }

    private boolean validAudience(JsonNode audience) {
        if (!audience.isArray()) {
            return false;
        }
        boolean expected = false;
        for (JsonNode entry : audience) {
            if (!entry.isTextual() || entry.textValue().isBlank()) {
                return false;
            }
            expected |= properties.audience().equals(entry.textValue());
        }
        return expected;
    }

    private static boolean numericDate(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() >= 0;
    }

    private static boolean validUuid(JsonNode claim) {
        String value = claim.textValue();
        return value != null && value.length() == 36 && UUID.fromString(value).toString().equals(value);
    }

    private static boolean validPermissions(JsonNode permissions) {
        if (!permissions.isArray()) {
            return false;
        }
        Set<String> unique = new HashSet<>();
        for (JsonNode claim : permissions) {
            String name = claim.textValue();
            if (name == null || name.isBlank() || name.length() > 50 || !name.equals(name.strip())
                    || name.codePoints().anyMatch(Character::isISOControl) || !unique.add(name)) {
                return false;
            }
        }
        return true;
    }
}
