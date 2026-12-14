package com.paylite.payments.controller;

import com.paylite.payments.dto.*;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.service.*;
import com.paylite.security.context.MerchantContext;

import jakarta.validation.Valid;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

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
    private final PaymentRefundService paymentRefundService;
    private final MerchantContext merchantContext;

    public PaymentController(
            PaymentService paymentService,
            PaymentConfirmationService paymentConfirmationService,
            PaymentCancellationService paymentCancellationService,
            PaymentHistoryService paymentHistoryService,
            PaymentRefundService paymentRefundService,
            MerchantContext merchantContext
    ) {
        this.paymentService = paymentService;
        this.paymentConfirmationService = paymentConfirmationService;
        this.paymentCancellationService = paymentCancellationService;
        this.paymentHistoryService = paymentHistoryService;
        this.paymentRefundService = paymentRefundService;
        this.merchantContext = merchantContext;
    }

    // Initiate a payment for the authenticated merchant.
    @PostMapping
    @ApiResponse(responseCode = "201", description = "Payment created")
    public ResponseEntity<CreatePaymentResponse> createPayment(
            @Valid @RequestBody CreatePaymentRequest request,
            @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        CreatePaymentResponse response = paymentService.createPayment(
                merchantId,
                request,
                idempotencyKey
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    // Confirm an existing merchant payment.
    @PostMapping("/{paymentId}/confirm")
    public ResponseEntity<ConfirmPaymentResponse> confirmPayment(
            @PathVariable UUID paymentId,
            @Valid @RequestBody ConfirmPaymentRequest request,
            @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        ConfirmPaymentResponse response =
                paymentConfirmationService.confirmPayment(
                        merchantId,
                        paymentId,
                        request,
                        idempotencyKey
                );

        return ResponseEntity.ok(response);
    }

    // Cancel an eligible merchant payment.
    @PostMapping("/{paymentId}/cancel")
    public ResponseEntity<CancelPaymentResponse> cancelPayment(
            @PathVariable UUID paymentId
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        CancelPaymentResponse response =
                paymentCancellationService.cancelPayment(
                        merchantId,
                        paymentId
                );

        return ResponseEntity.ok(response);
    }

    // Retrieve an individual merchant payment.
    @GetMapping("/{paymentId}")
    public ResponseEntity<PaymentHistoryResponse> getPayment(
            @PathVariable UUID paymentId
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        return ResponseEntity.ok(
                paymentHistoryService.getPayment(
                        merchantId,
                        paymentId
                )
        );
    }

    // Retrieve filtered, sorted and paginated merchant payment history.
    @GetMapping
    public ResponseEntity<PageResponse<PaymentHistoryResponse>> getPaymentHistory(
            @RequestParam(required = false) PaymentStatus status,

            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            Instant fromDate,

            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
            Instant toDate,

            @RequestParam(required = false) BigDecimal minAmount,
            @RequestParam(required = false) BigDecimal maxAmount,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDirection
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

    // Process a full or partial refund for a captured payment.
    @PostMapping("/{paymentId}/refund")
    public ResponseEntity<RefundResponse> refundPayment(
            @PathVariable UUID paymentId,
            @Valid @RequestBody RefundRequest request,
            @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        RefundResponse response =
                paymentRefundService.refundPayment(
                        merchantId,
                        paymentId,
                        request,
                        idempotencyKey
                );

        return ResponseEntity.ok(response);
    }
}
