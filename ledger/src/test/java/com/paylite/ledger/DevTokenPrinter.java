package com.paylite.ledger;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

public final class DevTokenPrinter {
    // LOCAL TEST ONLY. Never use the Module 1 signing private key in Ledger.
    public static void main(String[] args) throws Exception {
        String role = args.length > 0 ? args[0] : "PLATFORM_ADMIN";
        String merchant = args.length > 1 ? args[1] : "null";
        List<String> defaults = switch (role) {
            case "PLATFORM_ADMIN" -> TestJwt.ADMIN_GRANTS;
            case "MERCHANT_ADMIN", "MERCHANT_STAFF" -> List.of("LEDGER_READ");
            default -> throw new IllegalArgumentException("Unknown Module 1 role: " + role);
        };
        List<String> permissions = args.length > 2 ? List.of(args[2].split(",")) : defaults;
        String pem = Files.readString(Path.of("dev-keys/private.pem"))
                .replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").replaceAll("\\s", "");
        PrivateKey key = KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
        ObjectMapper json = new ObjectMapper();
        var claims = json.createObjectNode();
        claims.put("userId", UUID.randomUUID().toString());
        if ("null".equals(merchant)) claims.putNull("merchantId");
        else claims.put("merchantId", UUID.fromString(merchant).toString());
        claims.put("role", role);
        var grants = claims.putArray("permissions");
        permissions.forEach(grants::add);
        claims.put("iss", System.getenv().getOrDefault("PAYLITE_JWT_ISSUER", "paylite-merchant-access"));
        claims.putArray("aud").add(System.getenv().getOrDefault("PAYLITE_JWT_AUDIENCE", "paylite-api"));
        long now = Instant.now().getEpochSecond();
        claims.put("iat", now);
        claims.put("exp", now + 300);
        JWSObject jwt = new JWSObject(new JWSHeader.Builder(JWSAlgorithm.RS256).build(),
                new Payload(json.writeValueAsBytes(claims)));
        jwt.sign(new RSASSASigner(key));
        System.out.println(jwt.serialize());
    }
}
