
package com.paylite.security.config;

import com.paylite.security.context.MerchantContext;
import com.paylite.security.converter.JwtPermissionConverter;
import com.paylite.security.handler.JwtAccessDeniedHandler;
import com.paylite.security.handler.JwtAuthenticationEntryPoint;
import com.paylite.security.validator.JwtClaimsValidator;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.io.IOException;
import java.io.InputStream;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;

@Configuration
public class JwtSecurityConfig {

    @Bean
    public JwtDecoder jwtDecoder(
            @Value("${paylite.security.public-key-location}")
            Resource publicKeyResource,

            @Value("${paylite.security.issuer:paylite-merchant-access}")
            String issuer,

            @Value("${paylite.security.audience:paylite-api}")
            String audience
    ) throws IOException {

        RSAPublicKey publicKey;

        try (InputStream inputStream =
                     publicKeyResource.getInputStream()) {

            publicKey = RsaKeyConverters.x509()
                    .convert(inputStream);
        }

        // Require an RSA public key of at least 2048 bits.
        if (publicKey == null
                || publicKey.getModulus().bitLength() < 2048) {
            throw new IllegalArgumentException(
                    "RSA public key must be at least 2048 bits"
            );
        }

        NimbusJwtDecoder decoder = NimbusJwtDecoder
                .withPublicKey(publicKey)
                .signatureAlgorithm(SignatureAlgorithm.RS256)
                .build();

        // Validate claims after verifying the JWT signature.
        decoder.setJwtValidator(
                new JwtClaimsValidator(
                        issuer,
                        audience,
                        Clock.systemUTC()
                )
        );

        return decoder;
    }

    @Bean
    public JwtPermissionConverter jwtPermissionConverter() {
        return new JwtPermissionConverter();
    }

    @Bean
    public MerchantContext merchantContext() {
        return new MerchantContext();
    }

    @Bean
    public JwtAuthenticationEntryPoint jwtAuthenticationEntryPoint() {
        return new JwtAuthenticationEntryPoint();
    }

    @Bean
    public JwtAccessDeniedHandler jwtAccessDeniedHandler() {
        return new JwtAccessDeniedHandler();
    }
}
