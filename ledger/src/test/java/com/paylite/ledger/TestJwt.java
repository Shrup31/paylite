package com.paylite.ledger;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.paylite.ledger.security.LedgerJwtClaimsValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class TestJwt {
    private static final KeyPair KEYS = generate();
    public static final List<String> ADMIN_GRANTS = List.of("LEDGER_READ", "PAYOUT_CREATE", "TRIAL_BALANCE_READ", "LEDGER_REVERSE");
    private static final ObjectMapper JSON = new ObjectMapper();

    private static KeyPair generate() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return g.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static JwtDecoder decoder() {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEYS.getPublic())
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(new LedgerJwtClaimsValidator("paylite-merchant-access", "paylite-api", Clock.systemUTC()));
        return decoder;
    }

    public static ObjectNode claims(String role, UUID merchant, List<String> permissions, Duration validity) {
        ObjectNode c = JSON.createObjectNode();
        c.put("userId", UUID.randomUUID().toString());
        if (merchant == null) c.putNull("merchantId");
        else c.put("merchantId", merchant.toString());
        c.put("role", role);
        var grants = c.putArray("permissions");
        permissions.forEach(grants::add);
        c.put("iss", "paylite-merchant-access");
        c.putArray("aud").add("paylite-api");
        long now = Instant.now().getEpochSecond();
        c.put("iat", validity.isNegative() ? now + validity.getSeconds() - 60 : now);
        c.put("exp", now + validity.getSeconds());
        return c;
    }

    public static String sign(ObjectNode claims) {
        try {
            // Use raw JSON to explicitly sign merchantId:null for platform and service roles.
            JWSObject jwt = new JWSObject(new JWSHeader.Builder(JWSAlgorithm.RS256).build(),
                    new Payload(JSON.writeValueAsBytes(claims)));
            jwt.sign(new RSASSASigner(KEYS.getPrivate()));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String token(String role, UUID merchant, List<String> permissions, Duration validity) {
        return sign(claims(role, merchant, permissions, validity));
    }
}
