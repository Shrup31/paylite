package com.paylite.merchantaccess.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("paylite.auth.jwt")
public record TokenProperties(
        String issuer, String audience, Duration accessLifetime, Duration refreshLifetime,
        String privateKeyLocation, String publicKeyLocation
) {
    public TokenProperties {
        if (issuer == null || issuer.isBlank() || audience == null || audience.isBlank()
                || !wholeSeconds(accessLifetime) || !wholeSeconds(refreshLifetime)) {
            throw new IllegalArgumentException("JWT issuer, audience and positive whole-second lifetimes are required");
        }
    }

    private static boolean wholeSeconds(Duration duration) {
        return duration != null && duration.getSeconds() > 0 && duration.getNano() == 0;
    }
}
