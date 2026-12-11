package com.paylite.merchantaccess.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;

import java.security.KeyPair;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.util.stream.Stream;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TokenProperties.class)
class JwtConfiguration {

    @Bean
    KeyPair jwtKeyPair(ResourceLoader resources, TokenProperties properties) {
        return RsaKeyLoader.load(resources, properties.privateKeyLocation(), properties.publicKeyLocation());
    }

    @Bean
    AccessTokens accessTokens(KeyPair jwtKeyPair, TokenProperties properties, ObjectMapper json) {
        return new AccessTokens((RSAPrivateKey) jwtKeyPair.getPrivate(), properties, json);
    }

    @Bean
    JwtDecoder jwtDecoder(KeyPair jwtKeyPair, AccessTokens accessTokens, Clock clock) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) jwtKeyPair.getPublic())
                .signatureAlgorithm(SignatureAlgorithm.RS256)
                .build();
        decoder.setJwtValidator(jwt -> accessTokens.validate(jwt, clock));
        return decoder;
    }

    @Bean
    JwtAuthenticationConverter payliteJwtAuthenticationConverter() {
        var converter = new JwtAuthenticationConverter();
        converter.setPrincipalClaimName("userId");
        converter.setJwtGrantedAuthoritiesConverter(jwt -> Stream.concat(
                Stream.of("ROLE_" + jwt.getClaimAsString("role")),
                jwt.getClaimAsStringList("permissions").stream().map(permission -> "PERMISSION_" + permission)
        ).<GrantedAuthority>map(SimpleGrantedAuthority::new).toList());
        return converter;
    }
}
