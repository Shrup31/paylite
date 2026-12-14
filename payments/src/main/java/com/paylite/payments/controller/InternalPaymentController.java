package com.paylite.payments.controller;

import com.paylite.payments.dto.*;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.service.InvoicePaymentService;

import jakarta.validation.Valid;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.Parameter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@RestController
@SecurityRequirement(name = "internalToken")
@RequestMapping("/api/internal/payments/invoice")
public class InternalPaymentController {

    private final InvoicePaymentService invoicePaymentService;
    private final String internalToken;

    public InternalPaymentController(
            InvoicePaymentService invoicePaymentService,
            @Value("${paylite.internal.token:}")
            String internalToken
    ) {
        this.invoicePaymentService = invoicePaymentService;
        this.internalToken = internalToken;
    }

    @PostMapping("/initiate")
    @ApiResponse(responseCode = "201", description = "Payment created")
    public ResponseEntity<CreatePaymentResponse> initiate(
            @Parameter(hidden = true) @RequestHeader(value = "X-Internal-Token",
                    required = false) String token,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody InvoiceInitiateRequest request
    ) {
        validateToken(token);

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(invoicePaymentService.initiate(request, key));
    }

    @PostMapping("/{paymentId}/confirm")
    public ResponseEntity<InvoicePaymentResponse> confirm(
            @Parameter(hidden = true) @RequestHeader(value = "X-Internal-Token",
                    required = false) String token,
            @RequestHeader("Idempotency-Key") String key,
            @PathVariable UUID paymentId,
            @Valid @RequestBody InvoicePaymentRequest request
    ) {
        validateToken(token);

        return ResponseEntity.ok(
                invoicePaymentService.confirm(
                        paymentId, request, key
                )
        );
    }

    @PostMapping("/confirm")
    public ResponseEntity<InvoicePaymentResponse> pay(
            @Parameter(hidden = true) @RequestHeader(value = "X-Internal-Token",
                    required = false) String token,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody InvoicePaymentRequest request
    ) {
        validateToken(token);

        return ResponseEntity.ok(
                invoicePaymentService.pay(request, key)
        );
    }

    // Reject internal requests without a valid shared token.
    private void validateToken(String token) {
        if (internalToken.isBlank()
                || token == null
                || !MessageDigest.isEqual(
                internalToken.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8)
        )) {
            throw new PaymentException(
                    HttpStatus.UNAUTHORIZED,
                    "INVALID_INTERNAL_TOKEN",
                    "Invalid internal authentication"
            );
        }
    }
}