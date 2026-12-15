package com.paylite.security.handler;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

import java.io.IOException;
import java.util.UUID;

public class JwtAuthenticationEntryPoint implements AuthenticationEntryPoint {

    @Override
    public void commence(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull AuthenticationException exception
    ) throws IOException {

        String correlationId = response.getHeader("X-Correlation-Id");

        if (correlationId == null
                || !correlationId.matches("[A-Za-z0-9._-]{1,64}")) {
            correlationId = request.getHeader("X-Correlation-Id");
        }

        if (correlationId == null
                || !correlationId.matches("[A-Za-z0-9._-]{1,64}")) {
            correlationId = UUID.randomUUID().toString();
        }

        // Returns a standardized authentication error.
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        response.setHeader("X-Correlation-Id", correlationId);

        response.getWriter().write("""
                {
                    "type": "about:blank",
                    "title": "Unauthorized",
                    "status": 401,
                    "detail": "A valid access token is required.",
                    "code": "UNAUTHORIZED",
                    "correlationId": "%s"
                }
                """.formatted(correlationId));
    }
}