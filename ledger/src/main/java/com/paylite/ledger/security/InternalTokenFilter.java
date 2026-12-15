package com.paylite.ledger.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.List;

/** Constructed only by the posting chain. Never register as a servlet filter bean. */
public final class InternalTokenFilter extends OncePerRequestFilter {
    private enum Caller { PAYMENTS }

    private final byte[] expected;
    private final boolean legacyBearerEnabled;

    public InternalTokenFilter(String token, boolean legacyBearerEnabled) {
        if (token == null || token.isBlank() || token.contains(",")) {
            throw new IllegalArgumentException("A single Ledger internal token is required");
        }
        // Compatibility accepts an opaque service secret, never a JWT.
        // Use a randomly generated 64-character hex string in real configuration.
        if (legacyBearerEnabled && !token.matches("[A-Za-z0-9_-]{32,128}")) {
            throw new IllegalArgumentException(
                    "Legacy Ledger bearer compatibility requires a dedicated opaque service token");
        }
        this.expected = token.getBytes(StandardCharsets.UTF_8);
        this.legacyBearerEnabled = legacyBearerEnabled;
    }

    public static boolean isPayments(Object principal) {
        return principal == Caller.PAYMENTS;
    }

    private String suppliedToken(HttpServletRequest request) {
        List<String> internal = Collections.list(request.getHeaders("X-Internal-Token"));
        List<String> authorization = Collections.list(request.getHeaders("Authorization"));

        // Reject duplicates and ambiguous credentials. Never fall back after failure.
        if (internal.size() > 1 || authorization.size() > 1
                || (!internal.isEmpty() && !authorization.isEmpty())) {
            return null;
        }
        if (internal.size() == 1) {
            return internal.getFirst();
        }
        if (!legacyBearerEnabled || authorization.size() != 1) {
            return null;
        }
        String value = authorization.getFirst();
        if (!value.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String candidate = value.substring(7);
        // A regular RS256 JWT contains dots and is not a valid service secret.
        return candidate.matches("[A-Za-z0-9_-]{32,128}") ? candidate : null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws IOException, ServletException {
        String supplied = suppliedToken(request);
        var context = SecurityContextHolder.createEmptyContext();
        if (supplied != null
                && MessageDigest.isEqual(expected, supplied.getBytes(StandardCharsets.UTF_8))) {
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    Caller.PAYMENTS, null, List.of()));
        }
        SecurityContextHolder.setContext(context);
        chain.doFilter(request, response);
    }
}
