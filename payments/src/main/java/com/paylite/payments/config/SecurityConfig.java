package com.paylite.payments.config;

import com.paylite.security.config.JwtSecurityConfig;
import com.paylite.security.converter.JwtPermissionConverter;
import com.paylite.security.handler.JwtAccessDeniedHandler;
import com.paylite.security.handler.JwtAuthenticationEntryPoint;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@Import(JwtSecurityConfig.class)
public class SecurityConfig {

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtPermissionConverter jwtPermissionConverter,
            JwtAuthenticationEntryPoint authenticationEntryPoint,
            JwtAccessDeniedHandler accessDeniedHandler
    ) throws Exception {

        http
                .csrf(AbstractHttpConfigurer::disable)

                .sessionManagement(session -> session
                        .sessionCreationPolicy(
                                SessionCreationPolicy.STATELESS
                        ))

                .authorizeHttpRequests(auth -> auth

                        // Allows access to API documentation.
                        .requestMatchers(
                                "/swagger-ui.html",
                                "/swagger-ui/**",
                                "/v3/api-docs",
                                "/v3/api-docs/**"
                        ).permitAll()

                        // Internal endpoints validate their shared token.
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/internal/payments/invoice/initiate",
                                "/api/internal/payments/invoice/confirm",
                                "/api/internal/payments/invoice/*/confirm"
                        ).permitAll()

                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/payments",
                                "/api/payments/*/confirm"
                        ).hasAuthority("PAYMENT_CREATE")

                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/payments/*/cancel"
                        ).hasAuthority("PAYMENT_CANCEL")

                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/payments/*/refund"
                        ).hasAuthority("REFUND_CREATE")

                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/payments",
                                "/api/payments/*",
                                "/api/payments/*/refunds"
                        ).hasAuthority("PAYMENT_READ")

                        .anyRequest().denyAll()
                )

                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))

                .oauth2ResourceServer(oauth2 -> oauth2
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler)
                        .jwt(jwt -> jwt
                                .jwtAuthenticationConverter(
                                        jwtPermissionConverter
                                )));

        return http.build();
    }
}