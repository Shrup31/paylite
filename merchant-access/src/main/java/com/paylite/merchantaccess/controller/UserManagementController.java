package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.config.ApiProblem;
import com.paylite.merchantaccess.dto.request.CreateUserRequest;
import com.paylite.merchantaccess.dto.request.UpdateUserRequest;
import com.paylite.merchantaccess.dto.request.UserPageRequest;
import com.paylite.merchantaccess.dto.response.UserPage;
import com.paylite.merchantaccess.dto.response.UserView;
import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.exception.ApiException;
import com.paylite.merchantaccess.service.UserManagementService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping(path = "/api/v1/users", produces = MediaType.APPLICATION_JSON_VALUE)
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "400", description = "VALIDATION_ERROR",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = ApiProblem.class)))
@ApiResponse(responseCode = "401", description = "INVALID_TOKEN",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = ApiProblem.class)))
@ApiResponse(responseCode = "500", description = "INTERNAL_SERVER_ERROR",
        content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                schema = @Schema(implementation = ApiProblem.class)))
public class UserManagementController {

    private final UserManagementService service;

    public UserManagementController(UserManagementService service) {
        this.service = service;
    }

    @Operation(summary = "Create a user in the authenticated merchant",
            description = "Requires MERCHANT_ADMIN and USER_MANAGE.")
    @ApiResponse(responseCode = "201", description = "User created", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "403", description = "ACCESS_DENIED or ROLE_ASSIGNMENT_FORBIDDEN",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @ApiResponse(responseCode = "409", description = "USER_EMAIL_EXISTS",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @ApiResponse(responseCode = "415", description = "HTTP_415 for an unsupported content type",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public UserView create(@Valid @RequestBody CreateUserRequest request,
                           @Parameter(hidden = true) @AuthenticationPrincipal Jwt principal) {
        return service.create(principal, request);
    }

    @Operation(summary = "List enabled and disabled users in the authenticated merchant", parameters = {
            @Parameter(name = "page", in = ParameterIn.QUERY,
                    schema = @Schema(type = "integer", defaultValue = "0", minimum = "0")),
            @Parameter(name = "size", in = ParameterIn.QUERY,
                    schema = @Schema(type = "integer", defaultValue = "20", minimum = "1", maximum = "100")),
            @Parameter(name = "sort", in = ParameterIn.QUERY,
                    description = "One field (id, fullName, email, createdAt) followed by asc or desc",
                    schema = @Schema(type = "string", defaultValue = "createdAt,asc"))
    })
    @ApiResponse(responseCode = "200", description = "Tenant-scoped page", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "403", description = "ACCESS_DENIED. Requires current MERCHANT_ADMIN and USER_MANAGE.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @GetMapping
    public UserPage list(@Parameter(hidden = true) @RequestParam MultiValueMap<String, String> parameters,
                         @Parameter(hidden = true) @AuthenticationPrincipal Jwt principal) {
        return service.list(principal, UserPageRequest.from(parameters));
    }

    @Operation(summary = "Update a user in the authenticated merchant",
            description = "Requires MERCHANT_ADMIN and USER_MANAGE.")
    @ApiResponse(responseCode = "200", description = "Updated user", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "403", description = "ACCESS_DENIED or ROLE_ASSIGNMENT_FORBIDDEN",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @ApiResponse(responseCode = "404", description = "USER_NOT_FOUND",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @ApiResponse(responseCode = "409", description = "USER_EMAIL_EXISTS, SELF_ADMIN_CHANGE or LAST_ADMIN_REQUIRED",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @ApiResponse(responseCode = "415", description = "HTTP_415 for an unsupported content type",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @PatchMapping(path = "/{userId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public UserView update(@Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String userId,
                           @Valid @RequestBody UpdateUserRequest request,
                           @Parameter(hidden = true) @AuthenticationPrincipal Jwt principal) {
        return service.update(principal, userId(userId), request);
    }

    @Operation(summary = "Disable a user and revoke their refresh sessions")
    @ApiResponse(responseCode = "204", description = "User disabled or already disabled", content = @Content)
    @ApiResponse(responseCode = "403", description = "ACCESS_DENIED. Requires current MERCHANT_ADMIN and USER_MANAGE.",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @ApiResponse(responseCode = "404", description = "USER_NOT_FOUND",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @ApiResponse(responseCode = "409", description = "SELF_ADMIN_CHANGE or LAST_ADMIN_REQUIRED",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @PostMapping("/{userId}/disable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disable(@Parameter(schema = @Schema(type = "string", format = "uuid")) @PathVariable String userId,
                        @Parameter(hidden = true) @AuthenticationPrincipal Jwt principal) {
        service.disable(principal, userId(userId));
    }

    private static UUID userId(String rawId) {
        try {
            UUID id = UUID.fromString(rawId);
            if (id.toString().equalsIgnoreCase(rawId)) {
                return id;
            }
        } catch (IllegalArgumentException ignored) {
            // Return the same problem response for all invalid UUIDs.
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Invalid user ID");
    }
}
