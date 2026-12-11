package com.paylite.merchantaccess.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
import com.paylite.merchantaccess.support.OfflineTestTokens;
import com.paylite.merchantaccess.support.TestJwtKeys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RsaKeyConfigurationTest {

    @TempDir Path directory;

    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(JwtConfiguration.class)
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withBean(Clock.class, Clock::systemUTC)
            .withPropertyValues("paylite.auth.jwt.issuer=paylite-merchant-access", "paylite.auth.jwt.audience=paylite-api",
                    "paylite.auth.jwt.access-lifetime=5m", "paylite.auth.jwt.refresh-lifetime=7d");

    @ParameterizedTest
    @ValueSource(strings = {"missing-private", "missing-public", "unreadable", "invalid-private", "invalid-public",
            "undersized", "mismatched"})
    void invalidKeyConfigurationFailsStartupWithSafeMessage(String variant) throws Exception {
        KeyPair signing = variant.equals("undersized") ? TestJwtKeys.generate(1024) : TestJwtKeys.pair();
        KeyPair verification = variant.equals("mismatched") ? TestJwtKeys.generate(2048) : signing;
        Path privateKey = directory.resolve("private.pem");
        Path publicKey = directory.resolve("public.pem");
        if (!variant.equals("missing-private") && !variant.equals("unreadable")) {
            Files.writeString(privateKey, variant.equals("invalid-private")
                    ? "invalid-private-key-fixture" : TestJwtKeys.pem("PRIVATE KEY", signing.getPrivate()));
        }
        if (!variant.equals("missing-public")) {
            Files.writeString(publicKey, variant.equals("invalid-public")
                    ? "invalid-public-key-fixture" : TestJwtKeys.pem("PUBLIC KEY", verification.getPublic()));
        }
        String privateLocation = switch (variant) {
            case "missing-private" -> "";
            case "unreadable" -> directory.toUri().toString();
            default -> privateKey.toUri().toString();
        };
        configured(privateLocation, variant.equals("missing-public") ? "" : publicKey.toUri().toString())
                .run(result -> {
                    assertThat(result).hasFailed();
                    assertThat(result.getStartupFailure()).hasRootCauseMessage(
                            "Configure readable, matching PKCS#8 and SPKI RSA keys of at least 2048 bits");
                });
    }

    @Test
    void stableExternalKeysCanBeLoadedOnRepeatedStartup() throws Exception {
        KeyPair keys = TestJwtKeys.pair();
        Path privateKey = Files.writeString(directory.resolve("private.pem"), TestJwtKeys.pem("PRIVATE KEY", keys.getPrivate()));
        Path publicKey = Files.writeString(directory.resolve("public.pem"), TestJwtKeys.pem("PUBLIC KEY", keys.getPublic()));
        var configured = configured(privateKey.toUri().toString(), publicKey.toUri().toString());
        for (int attempt = 0; attempt < 2; attempt++) {
            configured.run(result -> {
                assertThat(result).hasNotFailed().hasSingleBean(JwtDecoder.class);
                assertThat(result.getBean(KeyPair.class).getPublic()).isEqualTo(keys.getPublic());
            });
        }
    }

    @Test
    void offlineFixturesVerifyWithExportedPublicKeyExceptWrongKeyAndIncludeNegativeCases() throws Exception {
        Instant now = Instant.parse("2026-12-01T10:00:00Z");
        OfflineTestTokens.generate(directory, now);
        String pem = Files.readString(directory.resolve("public.pem"));
        byte[] keyBytes = Base64.getMimeDecoder().decode(pem.replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", ""));
        var publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(keyBytes));
        var verifier = new RSASSAVerifier(publicKey);
        var json = new ObjectMapper();
        var platform = parseVerified("platform-admin", verifier);
        assertTrue(json.readTree(platform.getPayload().toBytes()).path("merchantId").isNull());
        assertThat(platform.getJWTClaimsSet().getStringClaim("role")).isEqualTo("PLATFORM_ADMIN");
        var admin = parseVerified("merchant-admin", verifier);
        var staff = parseVerified("merchant-staff", verifier);
        assertThat(admin.getJWTClaimsSet().getStringClaim("role")).isEqualTo("MERCHANT_ADMIN");
        assertThat(staff.getJWTClaimsSet().getStringClaim("role")).isEqualTo("MERCHANT_STAFF");
        assertThat(admin.getJWTClaimsSet().getStringClaim("merchantId"))
                .isEqualTo(staff.getJWTClaimsSet().getStringClaim("merchantId"));
        assertThat(parseVerified("expired", verifier).getJWTClaimsSet().getExpirationTime().toInstant()).isBefore(now);
        assertTrue(parseVerified("insufficient-permissions", verifier).getJWTClaimsSet()
                .getStringListClaim("permissions").isEmpty());
        assertFalse(parse("wrong-key").verify(verifier), "Wrong-key fixture accepted");
        try (var outputs = Files.list(directory)) {
            assertThat(outputs.count()).isEqualTo(7);
        }
    }

    private ApplicationContextRunner configured(String privateLocation, String publicLocation) {
        return context.withPropertyValues("paylite.auth.jwt.private-key-location=" + privateLocation,
                "paylite.auth.jwt.public-key-location=" + publicLocation);
    }

    private SignedJWT parseVerified(String name, RSASSAVerifier verifier) throws Exception {
        SignedJWT jwt = parse(name);
        assertTrue(jwt.verify(verifier), "Fixture did not verify with the exported public key");
        return jwt;
    }

    private SignedJWT parse(String name) throws Exception {
        return SignedJWT.parse(Files.readString(directory.resolve(name + ".jwt")));
    }
}
