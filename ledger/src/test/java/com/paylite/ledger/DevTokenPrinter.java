package com.paylite.ledger;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;

public final class DevTokenPrinter {
    public static void main(String[] args) throws Exception {
        String role = args.length > 0 ? args[0] : "PLATFORM_ADMIN";
        String merchant = args.length > 1 ? args[1] : "11111111-1111-1111-1111-111111111111";
        List<String> perms = args.length > 2 ? List.of(args[2].split(",")) : List.of("LEDGER_POST");
        String pem = Files.readString(Path.of("dev-keys/private.pem")).replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").replaceAll("\\s", "");
        PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
        JWTClaimsSet claims = new JWTClaimsSet.Builder().subject("dev-user").claim("userId", UUID.randomUUID().toString()).claim("merchantId", merchant).claim("role", role).claim("permissions", perms).issueTime(new Date()).expirationTime(Date.from(Instant.now().plus(8, java.time.temporal.ChronoUnit.HOURS))).build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        jwt.sign(new RSASSASigner(key));
        System.out.println(jwt.serialize());
    }
}
