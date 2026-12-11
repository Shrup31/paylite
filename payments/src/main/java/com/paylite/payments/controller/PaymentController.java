package com.paylite.payments.controller;

import com.paylite.payments.dto.CreatePaymentRequest;
import com.paylite.payments.dto.CreatePaymentResponse;
import com.paylite.payments.dto.ConfirmPaymentRequest;
import com.paylite.payments.dto.ConfirmPaymentResponse;
import com.paylite.payments.dto.CancelPaymentResponse;
import com.paylite.payments.service.PaymentService;
import com.paylite.payments.service.PaymentConfirmationService;
import com.paylite.payments.service.PaymentCancellationService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    private final PaymentService paymentService;
    private final PaymentConfirmationService paymentConfirmationService;
    private final PaymentCancellationService paymentCancellationService;

    public PaymentController(
            PaymentService paymentService,
            PaymentConfirmationService paymentConfirmationService,
            PaymentCancellationService paymentCancellationService
    ) {
        this.paymentService = paymentService;
        this.paymentConfirmationService = paymentConfirmationService;
        this.paymentCancellationService = paymentCancellationService;
    }

    // Initiate a payment with idempotency protection.
    @PostMapping
    public ResponseEntity<CreatePaymentResponse> createPayment(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(paymentService.createPayment(request, idempotencyKey));
    }

    // Confirm a payment using the selected payment method.
    @PostMapping("/{paymentId}/confirm")
    public ResponseEntity<ConfirmPaymentResponse> confirmPayment(
            //Extracts a value directly from the URL.
            @PathVariable("paymentId") UUID paymentId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody ConfirmPaymentRequest request
    ) {
        return ResponseEntity.ok(
                paymentConfirmationService.confirmPayment(
                        paymentId, request, idempotencyKey
                )
        );
    }

    // Cancel a payment before authorization.
    @PostMapping("/{paymentId}/cancel")
    public ResponseEntity<CancelPaymentResponse> cancelPayment(
            @PathVariable("paymentId") UUID paymentId
    ) {
        return ResponseEntity.ok(
                paymentCancellationService.cancelPayment(paymentId)
        );
    }
}