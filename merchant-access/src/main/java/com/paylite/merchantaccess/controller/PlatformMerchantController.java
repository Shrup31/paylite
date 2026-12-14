package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.config.ApiProblem;
import com.paylite.merchantaccess.dto.response.MerchantLifecycleResponse;
import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.exception.ApiException;
import com.paylite.merchantaccess.service.MerchantLifecycleService;
import com.paylite.merchantaccess.service.MerchantLifecycleService.Action;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping(path = "/api/v1/platform/merchants/{merchantId}", produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "200", description = "Committed merchant transition",
        content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                schema = @Schema(implementation = MerchantLifecycleResponse.class)))
@ApiResponse(responseCode = "400", description = "VALIDATION_ERROR for invalid UUIDs or unexpected input",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = ApiProblem.class)))
@ApiResponse(responseCode = "401", description = "INVALID_TOKEN for missing or invalid access tokens",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = ApiProblem.class)))
@ApiResponse(responseCode = "403", description = "ACCESS_DENIED for insufficient authority or ineligible actor",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = ApiProblem.class)))
@ApiResponse(responseCode = "404", description = "MERCHANT_NOT_FOUND",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = ApiProblem.class)))
@ApiResponse(responseCode = "409", description = "INVALID_MERCHANT_TRANSITION",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = ApiProblem.class)))
@ApiResponse(responseCode = "500", description = "INTERNAL_SERVER_ERROR on persistence or audit failure",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = ApiProblem.class)))
public class PlatformMerchantController {

    private final MerchantLifecycleService lifecycle;

    public PlatformMerchantController(MerchantLifecycleService lifecycle) {
        this.lifecycle = lifecycle;
    }

    @Operation(summary = "Approve a pending merchant", description = "Requires PLATFORM_ADMIN and MERCHANT_APPROVE.")
    @PostMapping("/approve")
    public MerchantLifecycleResponse approve(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String merchantId,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt actor) {
        return transition(merchantId, actor, Action.APPROVE);
    }

    @Operation(summary = "Reject a pending merchant", description = "Requires PLATFORM_ADMIN and MERCHANT_APPROVE.")
    @PostMapping("/reject")
    public MerchantLifecycleResponse reject(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String merchantId,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt actor) {
        return transition(merchantId, actor, Action.REJECT);
    }

    @Operation(summary = "Suspend an active merchant", description = "Requires PLATFORM_ADMIN and MERCHANT_SUSPEND.")
    @PostMapping("/suspend")
    public MerchantLifecycleResponse suspend(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String merchantId,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt actor) {
        return transition(merchantId, actor, Action.SUSPEND);
    }

    @Operation(summary = "Reactivate a suspended merchant",
            description = "Requires PLATFORM_ADMIN and MERCHANT_SUSPEND.")
    @PostMapping("/reactivate")
    public MerchantLifecycleResponse reactivate(
            @Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String merchantId,
            @Parameter(hidden = true) @AuthenticationPrincipal Jwt actor) {
        return transition(merchantId, actor, Action.REACTIVATE);
    }

    private MerchantLifecycleResponse transition(String merchantId, Jwt actor, Action action) {
        UUID targetId;
        try {
            targetId = UUID.fromString(merchantId);
            if (!targetId.toString().equalsIgnoreCase(merchantId)) {
                throw new IllegalArgumentException("Noncanonical UUID");
            }
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Invalid merchant ID");
        }
        return lifecycle.transition(targetId, UUID.fromString(actor.getClaimAsString("userId")), action);
    }
}
