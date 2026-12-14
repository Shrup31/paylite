package com.paylite.merchantaccess.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jwt.SignedJWT;
import com.paylite.merchantaccess.entity.Permission;
import com.paylite.merchantaccess.enums.RoleType;
import com.paylite.merchantaccess.repository.RoleRepository;
import com.paylite.merchantaccess.support.OfflineTestTokens;
import com.paylite.merchantaccess.support.TestJwtKeys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestJwtKeys.class)
class OfflineTestTokensIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    @TempDir Path directory;
    @Autowired JwtConfiguration configuration;
    @Autowired AccessTokens tokens;
    @Autowired RoleRepository roles;
    @Autowired ObjectMapper json;
    @Autowired SecurityFilterChain chain;
    @Autowired JwtAuthenticationConverter converter;

    private JwtDecoder decoder;

    @BeforeEach
    void generateAndTrustOnlyExportedKey() throws Exception {
        OfflineTestTokens.generate(directory, NOW);
        try (var stream = Files.newInputStream(directory.resolve("public.pem"))) {
            var key = RsaKeyConverters.x509().convert(stream);
            assertThat(key.getModulus().bitLength()).isGreaterThanOrEqualTo(2048);
            decoder = configuration.jwtDecoder(new KeyPair(key, null), tokens, Clock.fixed(NOW, ZoneOffset.UTC));
        }
    }

    @Test
    void positiveFixturesMatchWireProfileAndCompleteLiquibaseGrants() throws Exception {
        for (String name : List.of("platform-admin", "merchant-admin", "merchant-staff", "merchant-b-admin")) {
            String compact = read(name);
            var jwt = decoder.decode(compact);
            var claims = json.readTree(SignedJWT.parse(compact).getPayload().toBytes());
            assertThat(claims.properties()).hasSize(8);
            assertThat(claims.path("iss").textValue()).isEqualTo("paylite-merchant-access");
            assertThat(claims.path("aud")).isEqualTo(json.createArrayNode().add("paylite-api"));
            assertThat(jwt.getIssuedAt()).isEqualTo(NOW);
            assertThat(jwt.getExpiresAt()).isEqualTo(NOW.plusSeconds(300));
            var role = RoleType.valueOf(jwt.getClaimAsString("role"));
            var grants = roles.findByNameWithPermissions(role).orElseThrow().getPermissions()
                    .stream().map(Permission::getName).toList();
            assertThat(jwt.getClaimAsStringList("permissions")).as(name)
                    .containsExactlyInAnyOrderElementsOf(grants);
        }
    }

    @Test
    void verifierRejectsExpiredAndWrongKeyFixtures() throws Exception {
        String expired = read("expired");
        String wrongKey = read("wrong-key");
        assertThrows(JwtException.class, () -> decoder.decode(expired));
        assertThrows(JwtException.class, () -> decoder.decode(wrongKey));
    }

    @Test
    void teamRouteRequiresUserManageEvenForSignedMerchantAdmin() throws Exception {
        // Exercise the application's route policy before the service looks up a persisted actor.
        var policy = chain.getFilters().stream().filter(AuthorizationFilter.class::isInstance)
                .map(AuthorizationFilter.class::cast).findFirst().orElseThrow().getAuthorizationManager();
        var request = new MockHttpServletRequest("GET", "/api/v1/users");
        var admin = converter.convert(decoder.decode(read("merchant-admin")));
        var limited = converter.convert(decoder.decode(read("insufficient-permissions")));
        assertThat(limited.getName()).isEqualTo(admin.getName());
        assertThat(limited.getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_MERCHANT_ADMIN");
        assertThat(policy.authorize(() -> admin, request).isGranted()).isTrue();
        assertThat(policy.authorize(() -> limited, request).isGranted()).isFalse();
    }

    private String read(String name) throws IOException {
        return Files.readString(directory.resolve(name + ".jwt"));
    }
}
