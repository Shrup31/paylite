package com.paylite.security.converter;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;

public class JwtPermissionConverter
        implements Converter<Jwt, AbstractAuthenticationToken> {

    private final JwtAuthenticationConverter authenticationConverter;

    public JwtPermissionConverter() {

        JwtGrantedAuthoritiesConverter authoritiesConverter =
                new JwtGrantedAuthoritiesConverter();

        // Read permissions from PayLite's custom JWT claim.
        authoritiesConverter.setAuthoritiesClaimName("permissions");

        // Preserve permission names without adding a prefix.
        authoritiesConverter.setAuthorityPrefix("");

        authenticationConverter = new JwtAuthenticationConverter();
        authenticationConverter.setJwtGrantedAuthoritiesConverter(
                authoritiesConverter
        );

        authenticationConverter.setPrincipalClaimName("userId");
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {

        // Convert verified JWT claims into Spring Security authentication.
        return authenticationConverter.convert(jwt);
    }
}