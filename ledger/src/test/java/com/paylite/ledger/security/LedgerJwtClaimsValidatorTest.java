package com.paylite.ledger.security;

import com.paylite.ledger.TestJwt;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LedgerJwtClaimsValidatorTest {
    @Test void accepts_existing_module_one_roles() {
        var decoder = TestJwt.decoder();
        assertThat(decoder.decode(TestJwt.token("PLATFORM_ADMIN", null, TestJwt.ADMIN_GRANTS, Duration.ofMinutes(5))).getClaimAsString("role"))
                .isEqualTo("PLATFORM_ADMIN");
        assertThat(decoder.decode(TestJwt.token("MERCHANT_STAFF", UUID.randomUUID(), List.of(), Duration.ofMinutes(5))).getClaimAsString("role"))
                .isEqualTo("MERCHANT_STAFF");
        assertThat(decoder.decode(TestJwt.token("MERCHANT_ADMIN", UUID.randomUUID(), List.of("LEDGER_READ"), Duration.ofMinutes(5))).getClaimAsString("role"))
                .isEqualTo("MERCHANT_ADMIN");
    }

    @Test void rejects_wrong_issuer_audience_missing_claim_and_expired_token() {
        var decoder = TestJwt.decoder();
        var c = TestJwt.claims("PLATFORM_ADMIN", null, TestJwt.ADMIN_GRANTS, Duration.ofMinutes(5));
        c.put("iss","other-issuer");
        assertThatThrownBy(() -> decoder.decode(TestJwt.sign(c))).isInstanceOf(JwtException.class);
        c.put("iss","paylite-merchant-access");
        c.putArray("aud").add("wrong-audience");
        assertThatThrownBy(() -> decoder.decode(TestJwt.sign(c))).isInstanceOf(JwtException.class);
        c.putArray("aud").add("paylite-api");
        c.remove("merchantId");
        assertThatThrownBy(() -> decoder.decode(TestJwt.sign(c))).isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(TestJwt.token("MERCHANT_ADMIN", UUID.randomUUID(), List.of("LEDGER_READ"), Duration.ofSeconds(-1))))
                .isInstanceOf(JwtException.class);
    }

    @Test void rejects_role_authorities_in_permissions() {
        var decoder = TestJwt.decoder();
        var token = TestJwt.token("MERCHANT_ADMIN", UUID.randomUUID(),
                List.of("LEDGER_READ", "ROLE_PLATFORM_ADMIN"), Duration.ofMinutes(5));
        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test void rejects_unissued_service_role_and_merchant_post_grants() {
        var decoder = TestJwt.decoder();
        assertThatThrownBy(() -> decoder.decode(TestJwt.token("MERCHANT_ADMIN", UUID.randomUUID(), List.of("LEDGER_POST"), Duration.ofMinutes(5))))
                .isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(TestJwt.token("PAYMENTS_SERVICE", null, List.of("LEDGER_POST"), Duration.ofMinutes(5))))
                .isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(TestJwt.token("PAYMENTS_SERVICE", UUID.randomUUID(), List.of("LEDGER_POST"), Duration.ofMinutes(5))))
                .isInstanceOf(JwtException.class);
    }
}
