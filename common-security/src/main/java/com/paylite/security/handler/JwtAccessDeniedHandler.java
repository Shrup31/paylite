package com.paylite.security.handler;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.jspecify.annotations.NonNull;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;

import java.io.IOException;
import java.util.UUID;

public class JwtAccessDeniedHandler implements AccessDeniedHandler {

    @Override
    public void handle(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull AccessDeniedException exception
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

        // Returns a standardized authorization error.
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.setHeader("X-Correlation-Id", correlationId);

        response.getWriter().write("""
                {
                    "type": "about:blank",
                    "title": "Forbidden",
                    "status": 403,
                    "detail": "You do not have permission to access this resource.",
                    "code": "ACCESS_DENIED",
                    "correlationId": "%s"
                }
                """.formatted(correlationId));
    }
}