package com.paylite.ledger.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paylite.ledger.security.InternalTokenFilter;
import org.slf4j.MDC;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import com.paylite.ledger.security.LedgerJwtClaimsValidator;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

import java.io.IOException;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    private static void writeProblem(ObjectMapper mapper, HttpServletResponse res, int status,
                                     String code, String detail) throws IOException {
        res.setStatus(status);
        if (status == 401 && !res.containsHeader("WWW-Authenticate")) res.setHeader("WWW-Authenticate", "Bearer");
        res.setContentType("application/problem+json");
        mapper.writeValue(res.getOutputStream(), Map.of(
                "title", HttpStatus.valueOf(status).getReasonPhrase(),
                "correlationId", MDC.get("correlationId"),
                "status", status, "detail", detail, "code", code));
    }

    @Bean
    JwtDecoder ledgerJwtDecoder(
            @Value("${spring.security.oauth2.resourceserver.jwt.public-key-location}") Resource publicKey,
            @Value("${paylite.security.issuer:paylite-merchant-access}") String issuer,
            @Value("${paylite.security.audience:paylite-api}") String audience) throws IOException {
        RSAPublicKey key;
        try (var in = publicKey.getInputStream()) {
            key = RsaKeyConverters.x509().convert(in);
        }
        if (key == null || key.getModulus().bitLength() < 2048 || issuer.isBlank() || audience.isBlank()) {
            throw new IllegalArgumentException("Ledger requires a trusted RSA public key (>=2048 bits), issuer and audience");
        }
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(key)
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(new LedgerJwtClaimsValidator(issuer, audience, Clock.systemUTC()));
        return decoder;
    }

    @Bean
    @Order(1)
    SecurityFilterChain postingChain(HttpSecurity http, ObjectMapper mapper,
                                     @Value("${paylite.ledger.internal-token}") String token,
                                     @Value("${paylite.ledger.legacy-bearer-enabled:${PAYLITE_LEDGER_LEGACY_BEARER_ENABLED:false}}") boolean legacyBearerEnabled) throws Exception {
        return http.securityMatchers(s -> s.requestMatchers(HttpMethod.POST,
                        "/api/v1/ledger/capture", "/api/v1/ledger/refund"))
                .csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new InternalTokenFilter(token, legacyBearerEnabled), AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(a -> a.anyRequest().authenticated())
                .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) -> {
                    res.setHeader("WWW-Authenticate", "InternalToken");
                    writeProblem(mapper, res, 401, "UNAUTHORIZED", "Invalid or missing token");
                }))
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain chain(HttpSecurity http, ObjectMapper mapper, JwtDecoder jwtDecoder) throws Exception {
        http.csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.requestMatchers("/swagger-ui.html", "/swagger-ui/**",
                        "/v3/api-docs/**", "/openapi/ledger-api-v1.yaml").permitAll().anyRequest().authenticated())
                .headers(h -> h.frameOptions(f -> f.sameOrigin()))
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(jwtDecoder).jwtAuthenticationConverter(jwtConverter()))
                        .authenticationEntryPoint((req, res, ex) ->
                                writeProblem(mapper, res, 401, "UNAUTHORIZED", "Invalid or missing token")))
                .exceptionHandling(e -> e.accessDeniedHandler((req, res, ex) ->
                        writeProblem(mapper, res, 403, "FORBIDDEN", "Access denied")));
        return http.build();
    }

    private JwtAuthenticationConverter jwtConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setPrincipalClaimName("userId");
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Collection<GrantedAuthority> result = new ArrayList<>();
            String role = jwt.getClaimAsString("role");
            if (role != null) result.add(new SimpleGrantedAuthority("ROLE_" + role));
            List<String> permissions = jwt.getClaimAsStringList("permissions");
            if (permissions != null) permissions.forEach(p -> result.add(new SimpleGrantedAuthority(p)));
            return result;
        });
        return converter;
    }
}
