package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.config.ApiProblem;
import com.paylite.merchantaccess.dto.request.MerchantRegistrationRequest;
import com.paylite.merchantaccess.dto.response.MerchantRegistrationResponse;

import com.paylite.merchantaccess.service.MerchantService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/merchants")
public class MerchantController {

    private final MerchantService merchantService;


    public MerchantController(
            MerchantService merchantService
    ) {

        this.merchantService = merchantService;
    }


    @Operation(summary = "Register a pending merchant and its first administrator")
    @ApiResponse(responseCode = "201", description = "Merchant and administrator created",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = MerchantRegistrationResponse.class)))
    @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR for invalid fields or malformed JSON",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @ApiResponse(responseCode = "401", description = "INVALID_TOKEN if an invalid Bearer token is supplied",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @ApiResponse(responseCode = "409", description = "MERCHANT_EMAIL_EXISTS or USER_EMAIL_EXISTS",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @ApiResponse(responseCode = "415", description = "HTTP_415 for an unsupported content type",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @ApiResponse(responseCode = "500", description = "INTERNAL_SERVER_ERROR on registration or audit failure",
            content = @Content(mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    schema = @Schema(implementation = ApiProblem.class)))
    @PostMapping("/register")
    public ResponseEntity<MerchantRegistrationResponse> register(

            @Valid
            @RequestBody
            MerchantRegistrationRequest request

    ) {

        MerchantRegistrationResponse response =
                merchantService.register(request);

        return ResponseEntity

                .status(HttpStatus.CREATED)

                .body(response);
    }
}
