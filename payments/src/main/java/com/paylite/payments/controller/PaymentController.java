package com.paylite.payments.controller;

import com.paylite.payments.dto.CreatePaymentRequest;
import com.paylite.payments.dto.CreatePaymentResponse;
import com.paylite.payments.dto.ConfirmPaymentRequest;
import com.paylite.payments.dto.ConfirmPaymentResponse;
import com.paylite.payments.service.PaymentService;
import com.paylite.payments.service.PaymentConfirmationService;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    private final PaymentService paymentService;
    private final PaymentConfirmationService confirmationService;

    public PaymentController(
            PaymentService paymentService,
            PaymentConfirmationService confirmationService
    ) {
        this.paymentService = paymentService;
        this.confirmationService = confirmationService;
    }

    @PostMapping
    public ResponseEntity<CreatePaymentResponse> createPayment(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request
    ) {
        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(paymentService.createPayment(
                        request,
                        idempotencyKey
                ));
    }

    @PostMapping("/{paymentId}/confirm")
    public ResponseEntity<ConfirmPaymentResponse> confirmPayment(
            @PathVariable UUID paymentId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody ConfirmPaymentRequest request
    ) {
        return ResponseEntity.ok(
                confirmationService.confirmPayment(
                        paymentId,
                        request,
                        idempotencyKey
                )
        );
    }
}