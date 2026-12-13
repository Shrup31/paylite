package com.paylite.merchantaccess.security;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.exception.ProblemDetailsFactory;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;

import org.springframework.security.config.annotation.web.builders.HttpSecurity;

import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;

import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;

import org.springframework.security.config.http.SessionCreationPolicy;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;

import java.io.IOException;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final ProblemDetailsFactory problemFactory;

    private final ObjectMapper objectMapper;


    public SecurityConfig(
            ProblemDetailsFactory problemFactory,
            ObjectMapper objectMapper
    ) {

        this.problemFactory = problemFactory;

        this.objectMapper = objectMapper;
    }


    @Bean
    public PasswordEncoder passwordEncoder() {

        return new BCryptPasswordEncoder(12);
    }


    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtAuthenticationConverter payliteJwtAuthenticationConverter
    ) throws Exception {

        var paths = PathPatternRequestMatcher.withDefaults();
        var tokenExchanges = new OrRequestMatcher(
                paths.matcher(HttpMethod.POST, "/api/v1/auth/login"),
                paths.matcher(HttpMethod.POST, "/api/v1/auth/refresh"),
                paths.matcher(HttpMethod.POST, "/api/v1/auth/logout")
        );
        var bearerTokens = new DefaultBearerTokenResolver();
        AuthenticationEntryPoint bearerRequired = (request, response, exception) ->
                writeProblem(request, response, HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_TOKEN,
                        "Authentication required");

        http

                // This stage uses a stateless JSON API.
                .csrf(AbstractHttpConfigurer::disable)

                .formLogin(AbstractHttpConfigurer::disable)

                .httpBasic(AbstractHttpConfigurer::disable)

                .logout(AbstractHttpConfigurer::disable)

                .requestCache(AbstractHttpConfigurer::disable)

                .sessionManagement(session ->

                        session.sessionCreationPolicy(

                                SessionCreationPolicy.STATELESS
                        )
                )

                .authorizeHttpRequests(auth -> auth

                        .requestMatchers(tokenExchanges).permitAll()

                        // Public merchant registration
                        .requestMatchers(
                                HttpMethod.POST,
                                "/api/v1/merchants/register"
                        )
                        .permitAll()

                        // Development health endpoint
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/health"
                        )
                        .permitAll()

                        // Swagger documentation
                        .requestMatchers(
                                HttpMethod.GET,

                                "/swagger-ui.html",

                                "/swagger-ui/**",

                                "/v3/api-docs",

                                "/v3/api-docs/**"
                        )
                        .permitAll()

                        // Future business routes must opt in with their required authorities.
                        .anyRequest()
                        .denyAll()
                )

                .exceptionHandling(errors -> errors

                        .authenticationEntryPoint(bearerRequired)

                        .accessDeniedHandler(

                                (request, response, exception) ->

                                        writeProblem(

                                                request,

                                                response,

                                                HttpStatus.FORBIDDEN,

                                                ErrorCode.ACCESS_DENIED,

                                                "Access denied"
                                        )
                        )
                )
                .oauth2ResourceServer(resource -> resource
                        .authenticationEntryPoint(bearerRequired)
                        .bearerTokenResolver(request -> tokenExchanges.matches(request)
                                ? null : bearerTokens.resolve(request))
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(payliteJwtAuthenticationConverter)));

        return http.build();
    }


    private void writeProblem(
            HttpServletRequest request,
            HttpServletResponse response,
            HttpStatus status,
            ErrorCode code,
            String message
    ) throws IOException {

        ProblemDetail problem =
                problemFactory.create(

                        status,

                        code.name(),

                        message,

                        request
                );

        response.setStatus(
                status.value()
        );

        response.setContentType(
                MediaType.APPLICATION_PROBLEM_JSON_VALUE
        );

        if (status == HttpStatus.UNAUTHORIZED) {

            response.setHeader(
                    "WWW-Authenticate",
                    "Bearer"
            );
        }

        objectMapper.writeValue(

                response.getOutputStream(),

                problem
        );
    }
}
