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
                // Disable CSRF protection for bearer-token APIs.
                .csrf(AbstractHttpConfigurer::disable)

                // Configure stateless authentication.
                .sessionManagement(session -> session
                        .sessionCreationPolicy(
                                SessionCreationPolicy.STATELESS))

                .authorizeHttpRequests(auth -> auth

                        // Restrict payment operations to assigned permissions.
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/payments"
                        ).hasAuthority("PAYMENT_CREATE")

                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/payments/*/confirm"
                        ).hasAuthority("PAYMENT_CREATE")

                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/payments/*/cancel"
                        ).hasAuthority("PAYMENT_CANCEL")

                        // Restrict refunds to authorized users.
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/payments/*/refund"
                        ).hasAuthority("REFUND_CREATE")

                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/payments",
                                "/api/payments/*"
                        ).hasAuthority("PAYMENT_READ")

                        // Deny endpoints without an explicit security rule.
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
                                        jwtPermissionConverter)));

        return http.build();
    }
}