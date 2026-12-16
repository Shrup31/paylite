package com.paylite.invoices.config;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecurityConfigurationTest {

    private static final String ISSUER = "paylite-merchant-access";
    private static final String AUDIENCE = "paylite-api";

    @TempDir
    Path tempDir;

    private RSAPrivateKey privateKey;
    private JwtDecoder decoder;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        privateKey = (RSAPrivateKey) keyPair.getPrivate();

        String pem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(keyPair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----\n";
        Path publicKeyPath = tempDir.resolve("public.pem");
        Files.writeString(publicKeyPath, pem);

        decoder = new SecurityConfiguration().jwtDecoder(
                new DefaultResourceLoader(),
                publicKeyPath.toUri().toString(),
                ISSUER,
                AUDIENCE);
    }

    @Test
    void acceptsValidMerchantJwtAndRejectsWrongIssuerOrAudience() throws Exception {
        assertThat(decoder.decode(token(ISSUER, List.of(AUDIENCE), "MERCHANT_ADMIN",
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), List.of("INVOICE_READ"), privateKey))
                .getClaimAsString("role")).isEqualTo("MERCHANT_ADMIN");

        assertThatThrownBy(() -> decoder.decode(token("wrong-issuer", List.of(AUDIENCE), "MERCHANT_ADMIN",
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), List.of("INVOICE_READ"), privateKey)))
                .isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(token(ISSUER, List.of("wrong-audience"), "MERCHANT_ADMIN",
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), List.of("INVOICE_READ"), privateKey)))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void rejectsInvalidSignatureAndMalformedMerchantIdentity() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        RSAPrivateKey wrongKey = (RSAPrivateKey) generator.generateKeyPair().getPrivate();

        assertThatThrownBy(() -> decoder.decode(token(ISSUER, List.of(AUDIENCE), "MERCHANT_ADMIN",
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), List.of("INVOICE_READ"), wrongKey)))
                .isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(token(ISSUER, List.of(AUDIENCE), "MERCHANT_ADMIN",
                "not-a-uuid", UUID.randomUUID().toString(), List.of("INVOICE_READ"), privateKey)))
                .isInstanceOf(JwtException.class);
    }

    @Test
    void acceptsPlatformIdentityForPermissionDenialByAuthorization() throws Exception {
        assertThat(decoder.decode(platformToken())
                .getClaimAsString("role")).isEqualTo("PLATFORM_ADMIN");
    }

    private String platformToken() throws Exception {
        Instant now = Instant.now();
        String payload = """
                {"iss":"%s","aud":["%s"],"userId":"%s","merchantId":null,
                 "role":"PLATFORM_ADMIN","permissions":[],"iat":%d,"exp":%d}
                """.formatted(ISSUER, AUDIENCE, UUID.randomUUID(), now.getEpochSecond(),
                now.plusSeconds(300).getEpochSecond());
        JWSObject signedJwt = new JWSObject(new JWSHeader(JWSAlgorithm.RS256), new Payload(payload));
        signedJwt.sign(new RSASSASigner(privateKey));
        return signedJwt.serialize();
    }

    private String token(String issuer, List<String> audiences, String role, String userId,
                         String merchantId, List<String> permissions, RSAPrivateKey signingKey) throws Exception {
        Instant now = Instant.now();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .claim("aud", audiences)
                .claim("userId", userId)
                .claim("merchantId", merchantId)
                .claim("role", role)
                .claim("permissions", permissions)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(300)));
        SignedJWT signedJwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
        signedJwt.sign(new RSASSASigner(signingKey));
        return signedJwt.serialize();
    }
}
