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
import java.util.List;

/** Constructed only by the posting chain. Never register as a servlet filter bean. */
public final class InternalTokenFilter extends OncePerRequestFilter {
    private enum Caller { PAYMENTS }
    private final byte[] expected;

    public InternalTokenFilter(String token) {
        if (token == null || token.isBlank() || token.contains(",")) {
            throw new IllegalArgumentException("A single Ledger internal token is required");
        }
        expected = token.getBytes(StandardCharsets.UTF_8);
    }

    public static boolean isPayments(Object principal) {
        return principal == Caller.PAYMENTS;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws IOException, ServletException {
        var headers = request.getHeaders("X-Internal-Token");
        String token = headers.hasMoreElements() ? headers.nextElement() : null;
        var context = SecurityContextHolder.createEmptyContext();
        if (token != null && !headers.hasMoreElements()
                && MessageDigest.isEqual(expected, token.getBytes(StandardCharsets.UTF_8))) {
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    Caller.PAYMENTS, null, List.of()));
        }
        SecurityContextHolder.setContext(context);
        chain.doFilter(request, response);
    }
}
