package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.config.ApiProblem;
import com.paylite.merchantaccess.dto.request.LoginRequest;
import com.paylite.merchantaccess.dto.request.RefreshTokenRequest;
import com.paylite.merchantaccess.dto.response.TokenPair;
import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.exception.ApiException;
import com.paylite.merchantaccess.service.AuthenticationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/auth", consumes = MediaType.APPLICATION_JSON_VALUE)
@ApiResponse(responseCode = "400", description = "VALIDATION_ERROR for malformed requests or invalid fields",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = ApiProblem.class)))
@ApiResponse(responseCode = "415", description = "HTTP_415 for an unsupported content type",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = ApiProblem.class)))
@ApiResponse(responseCode = "500", description = "INTERNAL_SERVER_ERROR on persistence or audit failure",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = ApiProblem.class)))
public class AuthController {

    private final AuthenticationService authentication;

    public AuthController(AuthenticationService authentication) {
        this.authentication = authentication;
    }

    @Operation(summary = "Start a refresh session and issue an access token")
    @ApiResponse(responseCode = "200", description = "Issued token pair",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = TokenPair.class)))
    @ApiResponse(responseCode = "401", description = "INVALID_CREDENTIALS",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @PostMapping("/login")
    public ResponseEntity<TokenPair> login(@Valid @RequestBody LoginRequest request) {
        TokenPair pair = authentication.login(request)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_CREDENTIALS,
                        "Invalid credentials"));
        return tokenResponse(pair);
    }

    @Operation(summary = "Rotate a refresh token and issue an access token")
    @ApiResponse(responseCode = "200", description = "Rotated token pair",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = TokenPair.class)))
    @ApiResponse(responseCode = "401", description = "INVALID_REFRESH_TOKEN",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @PostMapping("/refresh")
    public ResponseEntity<TokenPair> refresh(@Valid @RequestBody RefreshTokenRequest request) {
        TokenPair pair = authentication.refresh(request.refreshToken())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_REFRESH_TOKEN,
                        "Invalid refresh token"));
        return tokenResponse(pair);
    }

    @Operation(summary = "Revoke a refresh session")
    @ApiResponse(responseCode = "204", description = "Logout processed", content = @Content)
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@Valid @RequestBody RefreshTokenRequest request) {
        authentication.logout(request.refreshToken());
        return ResponseEntity.noContent().build();
    }

    private static ResponseEntity<TokenPair> tokenResponse(TokenPair pair) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(pair);
    }
}
