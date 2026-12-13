package com.paylite.security.context;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.UUID;

public class MerchantContext {

    public UUID getMerchantId() {
        return getRequiredUuidClaim("merchantId");
    }

    public UUID getUserId() {
        return getRequiredUuidClaim("userId");
    }

    public String getRole() {
        return getAuthentication().getToken().getClaimAsString("role");
    }

    public boolean hasPermission(String permission) {

        // Check permissions assigned to the authenticated user.
        return getAuthentication().getAuthorities().stream()
                .anyMatch(authority ->
                        authority.getAuthority().equals(permission));
    }

    private UUID getRequiredUuidClaim(String claimName) {

        Object value = getAuthentication().getToken().getClaims().get(claimName);

        // Reject missing or malformed identity claims.
        if (!(value instanceof String claim) || claim.isBlank()) {
            throw new AccessDeniedException(
                    "Required identity claim is missing: " + claimName
            );
        }

        try {
            return UUID.fromString(claim);
        } catch (IllegalArgumentException exception) {
            throw new AccessDeniedException(
                    "Invalid identity claim: " + claimName
            );
        }
    }

    private JwtAuthenticationToken getAuthentication() {

        // Retrieve the verified authentication from the current security context.
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

        if (authentication instanceof JwtAuthenticationToken jwtAuthentication
                && jwtAuthentication.isAuthenticated()) {
            return jwtAuthentication;
        }

        throw new AuthenticationCredentialsNotFoundException(
                "JWT authentication is required."
        );
    }
}