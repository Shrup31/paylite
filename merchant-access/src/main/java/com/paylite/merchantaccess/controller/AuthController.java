package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.exception.ApiException;
import com.paylite.merchantaccess.generated.api.AuthenticationApi;
import com.paylite.merchantaccess.generated.dto.LoginRequest;
import com.paylite.merchantaccess.generated.dto.RefreshTokenRequest;
import com.paylite.merchantaccess.generated.dto.TokenPair;
import com.paylite.merchantaccess.service.AuthenticationService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AuthController implements AuthenticationApi {

    private final AuthenticationService authentication;
    private final RequestValidator validator;

    public AuthController(AuthenticationService authentication, RequestValidator validator) {
        this.authentication = authentication;
        this.validator = validator;
    }

    @Override
    public ResponseEntity<TokenPair> login(LoginRequest request, String xCorrelationId) {
        var input = new com.paylite.merchantaccess.dto.request.LoginRequest(request.getEmail(), request.getPassword());
        var pair = authentication.login(validator.validate(input))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_CREDENTIALS,
                        "Invalid credentials"));
        return tokenResponse(pair);
    }

    @Override
    public ResponseEntity<TokenPair> refreshTokens(RefreshTokenRequest request, String xCorrelationId) {
        var pair = authentication.refresh(request.getRefreshToken())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_REFRESH_TOKEN,
                        "Invalid refresh token"));
        return tokenResponse(pair);
    }

    @Override
    public ResponseEntity<Void> logout(RefreshTokenRequest request, String xCorrelationId) {
        authentication.logout(request.getRefreshToken());
        return ResponseEntity.noContent().build();
    }

    private static ResponseEntity<TokenPair> tokenResponse(com.paylite.merchantaccess.dto.response.TokenPair pair) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new TokenPair(
                pair.accessToken(), pair.refreshToken(), TokenPair.TokenTypeEnum.fromValue(pair.tokenType()),
                pair.expiresIn()));
    }
}
