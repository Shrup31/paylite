
package com.paylite.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.paylite.security.config.JwtSecurityConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class JwtSecurityConfigTest {

    private static KeyPair keyPair;
    private static JwtDecoder decoder;

    private static final String ISSUER = "paylite-merchant-access";
    private static final String AUDIENCE = "paylite-api";

    private static final String USER_ID =
            "abcdef12-1234-4567-8901-abcdef123456";

    private static final String MERCHANT_ID =
            "abcdef12-1234-4567-8901-abcdef654321";

    @BeforeAll
    static void setUp() throws Exception {
        keyPair = generateKeyPair(2048);

        decoder = new JwtSecurityConfig().jwtDecoder(
                publicKeyResource(keyPair),
                ISSUER,
                AUDIENCE
        );
    }

    private static KeyPair generateKeyPair(int size)
            throws Exception {

        KeyPairGenerator generator =
                KeyPairGenerator.getInstance("RSA");

        generator.initialize(size);
        return generator.generateKeyPair();
    }

    private static ByteArrayResource publicKeyResource(
            KeyPair keys) {

        String publicKey = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(
                keys.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----";

        return new ByteArrayResource(
                publicKey.getBytes(StandardCharsets.UTF_8));
    }

    private String validClaims() {
        long now = Instant.now().getEpochSecond();

        return """
                {
                    "userId":"%s",
                    "merchantId":"%s",
                    "role":"MERCHANT_ADMIN",
                    "permissions":["PAYMENT_CREATE","PAYMENT_READ"],
                    "iss":"%s",
                    "aud":["%s"],
                    "iat":%d,
                    "exp":%d
                }
                """.formatted(
                USER_ID,
                MERCHANT_ID,
                ISSUER,
                AUDIENCE,
                now - 10,
                now + 300
        );
    }

    private String signToken(String claims, KeyPair keys)
            throws Exception {

        // Sign raw JSON to preserve the original claim types.
        JWSObject token = new JWSObject(
                new JWSHeader(JWSAlgorithm.RS256),
                new Payload(claims)
        );

        token.sign(new RSASSASigner(keys.getPrivate()));

        return token.serialize();
    }

    private void assertRejected(String claims)
            throws Exception {

        String token = signToken(claims, keyPair);

        assertThrows(
                JwtException.class,
                () -> decoder.decode(token)
        );
    }

    private String replaceTimestamp(
            String claims, String name, String value) {

        return claims.replaceFirst(
                "\"" + name + "\":\\d+",
                "\"" + name + "\":" + value
        );
    }

    @Test
    void shouldAcceptValidToken() throws Exception {
        Jwt jwt = decoder.decode(
                signToken(validClaims(), keyPair));

        assertEquals(USER_ID, jwt.getClaimAsString("userId"));
        assertEquals(MERCHANT_ID,
                jwt.getClaimAsString("merchantId"));

        assertEquals("MERCHANT_ADMIN",
                jwt.getClaimAsString("role"));
    }

    @Test
    void shouldAcceptMerchantStaff() throws Exception {
        String claims = validClaims().replace(
                "MERCHANT_ADMIN", "MERCHANT_STAFF");

        assertDoesNotThrow(
                () -> decoder.decode(signToken(claims, keyPair)));
    }

    @Test
    void shouldAcceptEmptyPermissions() throws Exception {
        String claims = validClaims().replace(
                "[\"PAYMENT_CREATE\",\"PAYMENT_READ\"]",
                "[]"
        );

        assertDoesNotThrow(
                () -> decoder.decode(signToken(claims, keyPair)));
    }

    @Test
    void shouldRejectInvalidSignature() throws Exception {
        String token = signToken(
                validClaims(), generateKeyPair(2048));

        assertThrows(
                JwtException.class,
                () -> decoder.decode(token)
        );
    }

    @Test
    void shouldRejectExpiredToken() throws Exception {
        assertRejected(replaceTimestamp(
                validClaims(),
                "exp",
                String.valueOf(
                        Instant.now().minusSeconds(5)
                                .getEpochSecond())
        ));
    }

    @Test
    void shouldRejectExpirationAtCurrentTime()
            throws Exception {

        assertRejected(replaceTimestamp(
                validClaims(),
                "exp",
                String.valueOf(Instant.now().getEpochSecond())
        ));
    }

    @Test
    void shouldRejectMissingExpiration() throws Exception {
        assertRejected(validClaims().replaceFirst(
                ",\\s*\"exp\":\\d+", ""));
    }

    @Test
    void shouldRejectMissingIssuedAt() throws Exception {
        assertRejected(validClaims().replaceFirst(
                "\"iat\":\\d+,", ""));
    }

    @Test
    void shouldRejectFutureIssuedAt() throws Exception {
        assertRejected(replaceTimestamp(
                validClaims(),
                "iat",
                String.valueOf(
                        Instant.now().plusSeconds(60)
                                .getEpochSecond())
        ));
    }

    @Test
    void shouldRejectFutureNotBefore() throws Exception {
        String claims = validClaims().replace(
                "}",
                ",\"nbf\":"
                        + Instant.now().plusSeconds(60)
                        .getEpochSecond()
                        + "}"
        );

        assertRejected(claims);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"1234567890\"",
            "1234567890.5",
            "-1",
            "null",
            "9223372036854775808"
    })
    void shouldRejectInvalidTimestampTypes(String value)
            throws Exception {

        assertRejected(replaceTimestamp(
                validClaims(), "iat", value));
    }

    @Test
    void shouldRejectInvalidUserId() throws Exception {
        assertRejected(validClaims().replace(
                USER_ID, "invalid-id"));
    }

    @Test
    void shouldRejectUppercaseUuid() throws Exception {
        assertRejected(validClaims().replace(
                USER_ID, USER_ID.toUpperCase()));
    }

    @Test
    void shouldRejectInvalidMerchantId() throws Exception {
        assertRejected(validClaims().replace(
                MERCHANT_ID, "invalid-id"));
    }

    @Test
    void shouldRejectInvalidRole() throws Exception {
        assertRejected(validClaims().replace(
                "MERCHANT_ADMIN", "UNKNOWN"));
    }

    @Test
    void shouldRejectWrongIssuer() throws Exception {
        assertRejected(validClaims().replace(
                ISSUER, "unknown-issuer"));
    }

    @Test
    void shouldRejectWrongAudience() throws Exception {
        assertRejected(validClaims().replace(
                AUDIENCE, "unknown-audience"));
    }

    @Test
    void shouldRejectScalarAudience() throws Exception {
        assertRejected(validClaims().replace(
                "[\"" + AUDIENCE + "\"]",
                "\"" + AUDIENCE + "\""
        ));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"PAYMENT_CREATE\"",
            "[\"PAYMENT_CREATE\",\"PAYMENT_CREATE\"]",
            "[\"\"]",
            "[\" PAYMENT_CREATE\"]",
            "[\"PAYMENT_CREATE \"]",
            "[123]",
            "[null]",
            "[\"PAYMENT\\u0001CREATE\"]",
            "[\"ABCDEFGHIJKLMNOPQRSTUVWXYZABCDEFGHIJKLMNOPQRSTUVWXYZ\"]",
            "null"
    })
    void shouldRejectInvalidPermissions(String permissions)
            throws Exception {

        assertRejected(validClaims().replace(
                "[\"PAYMENT_CREATE\",\"PAYMENT_READ\"]",
                permissions
        ));
    }

    @Test
    void shouldAcceptPlatformAdminWithExplicitNull()
            throws Exception {

        String claims = validClaims()
                .replace("MERCHANT_ADMIN", "PLATFORM_ADMIN")
                .replace("\"" + MERCHANT_ID + "\"", "null")
                .replace(
                        "[\"PAYMENT_CREATE\",\"PAYMENT_READ\"]",
                        "[]"
                );

        Jwt jwt = decoder.decode(signToken(claims, keyPair));

        assertEquals("PLATFORM_ADMIN",
                jwt.getClaimAsString("role"));

        assertNull(jwt.getClaimAsString("merchantId"));
    }

    @Test
    void shouldRejectPlatformAdminWithMerchantId()
            throws Exception {

        assertRejected(validClaims().replace(
                "MERCHANT_ADMIN", "PLATFORM_ADMIN"));
    }

    @Test
    void shouldRejectMissingMerchantId() throws Exception {
        assertRejected(validClaims().replaceFirst(
                "\"merchantId\":\"[^\"]+\",", ""));
    }

    @Test
    void shouldRejectPlatformAdminWithMissingMerchantId()
            throws Exception {

        assertRejected(validClaims()
                .replace("MERCHANT_ADMIN", "PLATFORM_ADMIN")
                .replaceFirst(
                        "\"merchantId\":\"[^\"]+\",", ""));
    }

    @Test
    void shouldRejectMerchantWithNullMerchantId()
            throws Exception {

        assertRejected(validClaims().replace(
                "\"" + MERCHANT_ID + "\"", "null"));
    }

    @Test
    void shouldRejectDuplicateClaims() throws Exception {
        assertRejected(validClaims().replace(
                "}",
                ",\"role\":\"MERCHANT_ADMIN\"}"
        ));
    }

    @Test
    void shouldRejectTrailingJson() throws Exception {
        assertRejected(validClaims() + "{}");
    }

    @Test
    void shouldRejectWeakRsaKey() throws Exception {
        KeyPair weakKey = generateKeyPair(1024);

        assertThrows(
                IllegalArgumentException.class,
                () -> new JwtSecurityConfig().jwtDecoder(
                        publicKeyResource(weakKey),
                        ISSUER,
                        AUDIENCE
                )
        );
    }
}
