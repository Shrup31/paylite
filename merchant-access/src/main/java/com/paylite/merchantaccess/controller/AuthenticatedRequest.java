package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.dto.request.UserPageRequest;
import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.exception.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.servlet.HandlerMapping;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Servlet request proxy for context and raw values omitted from generated signatures. */
@Component
final class AuthenticatedRequest {

    private final HttpServletRequest request;

    AuthenticatedRequest(HttpServletRequest request) {
        this.request = request;
    }

    Jwt actor() {
        if (request.getUserPrincipal() instanceof JwtAuthenticationToken token && token.isAuthenticated()) {
            return token.getToken();
        }
        throw new AuthenticationCredentialsNotFoundException("Authentication required");
    }

    // Java UUID parsing also accepts short groups. Compare with MVC's unconverted path value.
    UUID requireFullId(String name, UUID id) {
        var variables = (Map<?, ?>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (variables.get(name) instanceof String raw && id.toString().equalsIgnoreCase(raw)) {
            return id;
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR,
                name.equals("merchantId") ? "Invalid merchant ID" : "Invalid user ID");
    }

    UserPageRequest pagination() {
        // Typed defaults hide empty, repeated and non-decimal parameters.
        var parameters = new LinkedMultiValueMap<String, String>();
        request.getParameterMap().forEach((name, values) -> parameters.put(name, List.of(values)));
        return UserPageRequest.from(parameters);
    }
}
