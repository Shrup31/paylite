package com.paylite.invoices.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jwt.SignedJWT;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.time.Duration;
import java.time.Instant;
import org.springframework.security.core.GrantedAuthority;

@Configuration
@EnableMethodSecurity
public class SecurityConfiguration {

    private static final Logger LOGGER = LoggerFactory.getLogger(SecurityConfiguration.class);

    @Bean
    JwtDecoder jwtDecoder(ResourceLoader resourceLoader,
                          @Value("${paylite.security.public-key-location:}") String keyLocation,
                          @Value("${paylite.security.issuer}") String issuer,
                          @Value("${paylite.security.audience}") String audience) {
        if (keyLocation == null || keyLocation.isBlank()) {
            LOGGER.warn("No Module 1 RS256 public key configured; authenticated invoice APIs will reject requests");
            return token -> {
                throw new JwtException("Module 1 RS256 public key is not configured");
            };
        }
        try {
            Resource resource = resourceLoader.getResource(keyLocation);
            String pem;
            try (var input = resource.getInputStream()) {
                pem = new String(input.readAllBytes(), StandardCharsets.US_ASCII)
                        .replace("-----BEGIN PUBLIC KEY-----", "")
                        .replace("-----END PUBLIC KEY-----", "")
                        .replaceAll("\\s", "");
            }
            byte[] encoded = Base64.getDecoder().decode(pem);
            RSAPublicKey publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(encoded));
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(publicKey).build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                    new JwtTimestampValidator(Duration.ZERO),
                    new JwtIssuerValidator(issuer),
                    payLiteClaimsValidator(audience)));
            return decoder;
        } catch (IOException | java.security.GeneralSecurityException | IllegalArgumentException exception) {
            throw new IllegalStateException("Could not load Module 1 RS256 public key from " + keyLocation, exception);
        }
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper objectMapper) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .headers(headers -> headers.frameOptions(frame -> frame.sameOrigin()))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers("/api/public/**", "/swagger-ui/**", "/swagger-ui.html",
                                "/v3/api-docs/**").permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint(authenticationEntryPoint(objectMapper)))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(authenticationEntryPoint(objectMapper))
                        .accessDeniedHandler(accessDeniedHandler(objectMapper)));
        return http.build();
    }

    private OAuth2TokenValidator<Jwt> payLiteClaimsValidator(String expectedAudience) {
        return jwt -> {
            try {
                Object rawAudience = jwt.getClaims().get("aud");
                Object rawPermissions = jwt.getClaims().get("permissions");
                String role = jwt.getClaimAsString("role");
                String userId = jwt.getClaimAsString("userId");
                String merchantId = jwt.getClaimAsString("merchantId");
                Instant issuedAt = jwt.getIssuedAt();
                Instant expiresAt = jwt.getExpiresAt();
                Instant now = Instant.now();

                boolean validMerchant = ("MERCHANT_ADMIN".equals(role) || "MERCHANT_STAFF".equals(role))
                        && isCanonicalUuid(merchantId);
                boolean validPlatform = "PLATFORM_ADMIN".equals(role)
                        && merchantId == null && hasNullMerchantClaim(jwt);
                boolean valid = isCanonicalUuid(userId)
                        && (validMerchant || validPlatform)
                        && rawAudience instanceof Collection<?> audience
                        && audience.stream().allMatch(value ->
                                value instanceof String text && !text.isBlank())
                        && audience.contains(expectedAudience)
                        && rawPermissions instanceof List<?> permissions
                        && permissions.stream().allMatch(String.class::isInstance)
                        && permissions.stream().map(String.class::cast).allMatch(permission ->
                                !permission.isBlank() && permission.length() <= 50
                                        && permission.equals(permission.strip())
                                        && permission.codePoints().noneMatch(Character::isISOControl))
                        && permissions.stream().distinct().count() == permissions.size()
                        && issuedAt != null && expiresAt != null
                        && !issuedAt.isAfter(now) && expiresAt.isAfter(now)
                        && expiresAt.isAfter(issuedAt);
                if (valid) {
                    return OAuth2TokenValidatorResult.success();
                }
            } catch (RuntimeException ignored) {
                // Malformed identity or permission claims are invalid.
            }
            return OAuth2TokenValidatorResult.failure(
                    new OAuth2Error("invalid_token", "Invalid PayLite JWT claims", null));
        };
    }

    private boolean isCanonicalUuid(String value) {
        if (value == null || value.length() != 36) {
            return false;
        }
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private boolean hasNullMerchantClaim(Jwt jwt) {
        try {
            var claims = SignedJWT.parse(jwt.getTokenValue()).getJWTClaimsSet();
            return claims.getClaims().containsKey("merchantId")
                    && claims.getClaim("merchantId") == null;
        } catch (java.text.ParseException exception) {
            return false;
        }
    }

    private JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            List<String> permissions = jwt.getClaimAsStringList("permissions");
            if (permissions == null) {
                return List.of();
            }
            return permissions.stream().<GrantedAuthority>map(SimpleGrantedAuthority::new).toList();
        });
        return converter;
    }

    private AuthenticationEntryPoint authenticationEntryPoint(ObjectMapper objectMapper) {
        return (request, response, exception) -> writeProblem(objectMapper, request.getRequestURI(), response,
                HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "A valid bearer token is required");
    }

    private AccessDeniedHandler accessDeniedHandler(ObjectMapper objectMapper) {
        return (request, response, exception) -> writeProblem(objectMapper, request.getRequestURI(), response,
                HttpStatus.FORBIDDEN, "FORBIDDEN", "The token does not have permission for this action");
    }

    private void writeProblem(ObjectMapper objectMapper, String path, jakarta.servlet.http.HttpServletResponse response,
                              HttpStatus status, String code, String detail) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        String correlationId = MDC.get("correlationId");
        if (correlationId == null) {
            correlationId = response.getHeader(CorrelationIdFilter.HEADER_NAME);
        }
        if (correlationId == null) {
            correlationId = UUID.randomUUID().toString();
            response.setHeader(CorrelationIdFilter.HEADER_NAME, correlationId);
        }
        objectMapper.writeValue(response.getOutputStream(), Map.of(
                "type", "about:blank",
                "title", status.getReasonPhrase(),
                "status", status.value(),
                "detail", detail,
                "instance", path.replaceAll("(/api/public/payment-links/)[^/?]+", "$1redacted"),
                "code", code,
                "correlationId", correlationId));
    }
}
