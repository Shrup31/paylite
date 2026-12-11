package com.paylite.ledger.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    private static void writeProblem(ObjectMapper m, HttpServletResponse res, int s, String c, String d) throws IOException {
        res.setStatus(s);
        res.setContentType("application/problem+json");
        m.writeValue(res.getOutputStream(), Map.of("title", HttpStatus.valueOf(s).getReasonPhrase(), "status", s, "detail", d, "code", c));
    }

    @Bean
    SecurityFilterChain chain(HttpSecurity http, ObjectMapper mapper) throws Exception {
        http.csrf(c -> c.disable()).sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS)).authorizeHttpRequests(a -> a.requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").permitAll().anyRequest().authenticated()).headers(h -> h.frameOptions(f -> f.sameOrigin())).oauth2ResourceServer(o -> o.jwt(j -> j.jwtAuthenticationConverter(jwtConverter())).authenticationEntryPoint((req, res, ex) -> writeProblem(mapper, res, 401, "UNAUTHORIZED", "Invalid or missing token"))).exceptionHandling(e -> e.accessDeniedHandler((req, res, ex) -> writeProblem(mapper, res, 403, "FORBIDDEN", "Access denied")));
        return http.build();
    }

    private JwtAuthenticationConverter jwtConverter() {
        JwtAuthenticationConverter c = new JwtAuthenticationConverter();
        c.setJwtGrantedAuthoritiesConverter(jwt -> {
            Collection<GrantedAuthority> out = new ArrayList<>();
            String r = jwt.getClaimAsString("role");
            if (r != null) out.add(new SimpleGrantedAuthority("ROLE_" + r));
            List<String> p = jwt.getClaimAsStringList("permissions");
            if (p != null) p.forEach(x -> out.add(new SimpleGrantedAuthority(x)));
            return out;
        });
        return c;
    }
}
