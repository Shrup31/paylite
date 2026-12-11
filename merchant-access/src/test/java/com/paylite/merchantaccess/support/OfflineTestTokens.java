package com.paylite.merchantaccess.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paylite.merchantaccess.enums.RoleType;
import com.paylite.merchantaccess.security.AccessTokens;
import com.paylite.merchantaccess.security.TokenProperties;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.interfaces.RSAPrivateKey;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class OfflineTestTokens {

    private OfflineTestTokens() {
    }

    public static void main(String[] args) throws IOException {
        Path directory = Files.createTempDirectory("paylite-offline-jwt-");
        generate(directory, Instant.now());
        System.out.println("Disposable JWT fixtures saved in " + directory);
    }

    public static void generate(Path directory, Instant now) throws IOException {
        var keys = TestJwtKeys.generate(2048);
        var wrongKeys = TestJwtKeys.generate(2048);
        var properties = new TokenProperties("paylite-merchant-access", "paylite-api", Duration.ofMinutes(5),
                Duration.ofDays(7), null, null);
        var json = new ObjectMapper();
        var signer = new AccessTokens((RSAPrivateKey) keys.getPrivate(), properties, json);
        var wrongSigner = new AccessTokens((RSAPrivateKey) wrongKeys.getPrivate(), properties, json);
        Instant deadline = now.plus(properties.accessLifetime());
        UUID tenant = UUID.randomUUID();
        UUID staff = UUID.randomUUID();
        UUID admin = UUID.randomUUID();
        List<String> staffGrants = List.of("PAYMENT_READ");
        List<String> adminGrants = List.of("USER_MANAGE", "PAYMENT_CREATE", "REFUND_CREATE");
        Files.writeString(directory.resolve("public.pem"), TestJwtKeys.pem("PUBLIC KEY", keys.getPublic()));
        write(directory, "platform-admin", signer.issue(UUID.randomUUID(), null, RoleType.PLATFORM_ADMIN,
                List.of("MERCHANT_APPROVE"), now, deadline));
        write(directory, "merchant-admin", signer.issue(admin, tenant, RoleType.MERCHANT_ADMIN,
                adminGrants, now, deadline));
        write(directory, "merchant-staff", signer.issue(staff, tenant, RoleType.MERCHANT_STAFF,
                staffGrants, now, deadline));
        write(directory, "expired", signer.issue(staff, tenant, RoleType.MERCHANT_STAFF,
                staffGrants, now.minusSeconds(600), now.minusSeconds(1)));
        write(directory, "wrong-key", wrongSigner.issue(staff, tenant, RoleType.MERCHANT_STAFF,
                staffGrants, now, deadline));
        write(directory, "insufficient-permissions", signer.issue(admin, tenant, RoleType.MERCHANT_ADMIN,
                List.of(), now, deadline));
    }

    private static void write(Path directory, String name, String token) throws IOException {
        Files.writeString(directory.resolve(name + ".jwt"), token);
    }
}
