package com.paylite.merchantaccess.security;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.exception.ProblemDetailsFactory;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;

import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;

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
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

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
        var approvalRoutes = new OrRequestMatcher(
                paths.matcher(HttpMethod.POST, "/api/v1/platform/merchants/{merchantId}/approve"),
                paths.matcher(HttpMethod.POST, "/api/v1/platform/merchants/{merchantId}/reject")
        );
        var suspensionRoutes = new OrRequestMatcher(
                paths.matcher(HttpMethod.POST, "/api/v1/platform/merchants/{merchantId}/suspend"),
                paths.matcher(HttpMethod.POST, "/api/v1/platform/merchants/{merchantId}/reactivate")
        );
        var listUsers = paths.matcher(HttpMethod.GET, "/api/v1/users");
        var editUsers = new OrRequestMatcher(
                paths.matcher(HttpMethod.POST, "/api/v1/users"),
                paths.matcher(HttpMethod.PATCH, "/api/v1/users/{userId}")
        );
        var disableUser = paths.matcher(HttpMethod.POST, "/api/v1/users/{userId}/disable");
        var teamRoutes = new OrRequestMatcher(listUsers, editUsers, disableUser);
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

                        .requestMatchers(approvalRoutes)
                        .access(AuthorizationManagers.allOf(
                                AuthorityAuthorizationManager.hasRole("PLATFORM_ADMIN"),
                                AuthorityAuthorizationManager.hasAuthority("PERMISSION_MERCHANT_APPROVE")))
                        .requestMatchers(suspensionRoutes)
                        .access(AuthorizationManagers.allOf(
                                AuthorityAuthorizationManager.hasRole("PLATFORM_ADMIN"),
                                AuthorityAuthorizationManager.hasAuthority("PERMISSION_MERCHANT_SUSPEND")))
                        .requestMatchers(teamRoutes)
                        .access(AuthorizationManagers.allOf(
                                AuthorityAuthorizationManager.hasRole("MERCHANT_ADMIN"),
                                AuthorityAuthorizationManager.hasAuthority("PERMISSION_USER_MANAGE")))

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
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(payliteJwtAuthenticationConverter)))
                .addFilterAfter(rejectUnexpectedInput(
                                new OrRequestMatcher(approvalRoutes, suspensionRoutes, listUsers, disableUser),
                                new OrRequestMatcher(approvalRoutes, suspensionRoutes, editUsers, disableUser)),
                        AuthorizationFilter.class);

        return http.build();
    }

    // Check raw input after Bearer authorization and before MVC can parse a multipart request.
    private OncePerRequestFilter rejectUnexpectedInput(RequestMatcher bodyless, RequestMatcher noQuery) {
        return new OncePerRequestFilter() {
            @Override
            protected boolean shouldNotFilter(HttpServletRequest request) {
                return !bodyless.matches(request) && !noQuery.matches(request);
            }

            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                            FilterChain chain) throws ServletException, IOException {
                if ((noQuery.matches(request) && request.getQueryString() != null)
                        || (bodyless.matches(request) && (request.getContentLengthLong() > 0
                        || request.getInputStream().read() != -1))) {
                    writeProblem(request, response, HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR,
                            "Unexpected request body or query parameters");
                    return;
                }
                chain.doFilter(request, response);
            }
        };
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
