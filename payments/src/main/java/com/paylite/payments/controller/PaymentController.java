package com.paylite.payments.controller;

import com.paylite.payments.dto.*;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.service.PaymentService;
import com.paylite.payments.service.PaymentConfirmationService;
import com.paylite.payments.service.PaymentCancellationService;
import com.paylite.payments.service.PaymentHistoryService;
import com.paylite.security.context.MerchantContext;

import jakarta.validation.Valid;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    private final PaymentService paymentService;
    private final PaymentConfirmationService paymentConfirmationService;
    private final PaymentCancellationService paymentCancellationService;
    private final PaymentHistoryService paymentHistoryService;
    private final MerchantContext merchantContext;

    public PaymentController(
            PaymentService paymentService,
            PaymentConfirmationService paymentConfirmationService,
            PaymentCancellationService paymentCancellationService,
            PaymentHistoryService paymentHistoryService,
            MerchantContext merchantContext
    ) {
        this.paymentService = paymentService;
        this.paymentConfirmationService = paymentConfirmationService;
        this.paymentCancellationService = paymentCancellationService;
        this.paymentHistoryService = paymentHistoryService;
        this.merchantContext = merchantContext;
    }

    // Initiate a payment for the authenticated merchant.
    @PostMapping
    public ResponseEntity<CreatePaymentResponse> createPayment(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(paymentService.createPayment(
                        merchantId,
                        request,
                        idempotencyKey
                ));
    }

    // Confirm a merchant-owned payment.
    @PostMapping("/{paymentId}/confirm")
    public ResponseEntity<ConfirmPaymentResponse> confirmPayment(
            @PathVariable("paymentId") UUID paymentId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody ConfirmPaymentRequest request
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        return ResponseEntity.ok(
                paymentConfirmationService.confirmPayment(
                        merchantId,
                        paymentId,
                        request,
                        idempotencyKey
                )
        );
    }

    // Cancel a merchant-owned payment.
    @PostMapping("/{paymentId}/cancel")
    public ResponseEntity<CancelPaymentResponse> cancelPayment(
            @PathVariable("paymentId") UUID paymentId
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        return ResponseEntity.ok(
                paymentCancellationService.cancelPayment(
                        merchantId,
                        paymentId
                )
        );
    }

    // Retrieve individual payment details.
    @GetMapping("/{paymentId}")
    public ResponseEntity<PaymentHistoryResponse> getPayment(
            @PathVariable("paymentId") UUID paymentId
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        return ResponseEntity.ok(
                paymentHistoryService.getPayment(
                        merchantId,
                        paymentId
                )
        );
    }

    // Retrieve filtered and paginated payment history.
    @GetMapping
    public ResponseEntity<PageResponse<PaymentHistoryResponse>>
    getPaymentHistory(

            @RequestParam(required = false)
            PaymentStatus status,

            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            Instant fromDate,

            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            Instant toDate,

            @RequestParam(required = false)
            BigDecimal minAmount,

            @RequestParam(required = false)
            BigDecimal maxAmount,

            @RequestParam(defaultValue = "0")
            int page,

            @RequestParam(defaultValue = "20")
            int size,

            @RequestParam(defaultValue = "createdAt")
            String sortBy,

            @RequestParam(defaultValue = "desc")
            String sortDirection
    ) {

        UUID merchantId = merchantContext.getMerchantId();

        return ResponseEntity.ok(
                paymentHistoryService.getPaymentHistory(
                        merchantId,
                        status,
                        fromDate,
                        toDate,
                        minAmount,
                        maxAmount,
                        page,
                        size,
                        sortBy,
                        sortDirection
                )
        );
    }
}