package com.paylite.payments.controller;

import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.generated.api.PaymentsApi;
import com.paylite.payments.generated.dto.*;
import com.paylite.payments.mapper.PaymentDtoMapper;
import com.paylite.payments.service.*;
import com.paylite.security.context.MerchantContext;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

@RestController
public class PaymentController implements PaymentsApi {

    private final PaymentService paymentService;
    private final PaymentConfirmationService paymentConfirmationService;
    private final PaymentCancellationService paymentCancellationService;
    private final PaymentHistoryService paymentHistoryService;
    private final PaymentRefundService paymentRefundService;
    private final MerchantContext merchantContext;
    private final PaymentDtoMapper paymentDtoMapper;

    public PaymentController(
            PaymentService paymentService,
            PaymentConfirmationService paymentConfirmationService,
            PaymentCancellationService paymentCancellationService,
            PaymentHistoryService paymentHistoryService,
            PaymentRefundService paymentRefundService,
            MerchantContext merchantContext,
            PaymentDtoMapper paymentDtoMapper
    ) {
        this.paymentService = paymentService;
        this.paymentConfirmationService = paymentConfirmationService;
        this.paymentCancellationService = paymentCancellationService;
        this.paymentHistoryService = paymentHistoryService;
        this.paymentRefundService = paymentRefundService;
        this.merchantContext = merchantContext;
        this.paymentDtoMapper = paymentDtoMapper;
    }

    @Override
    public ResponseEntity<CreatePaymentResponse> createPayment(
            String idempotencyKey,
            CreatePaymentRequest createPaymentRequest,
            String xCorrelationId
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        var request = paymentDtoMapper.toCreateRequest(
                createPaymentRequest
        );

        var response = paymentService.createPayment(
                merchantId,
                request,
                idempotencyKey
        );

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(paymentDtoMapper.toCreateResponse(response));
    }

    @Override
    public ResponseEntity<ConfirmPaymentResponse> confirmPayment(
            UUID paymentId,
            String idempotencyKey,
            ConfirmPaymentRequest confirmPaymentRequest,
            String xCorrelationId
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        var request = paymentDtoMapper.toConfirmRequest(
                confirmPaymentRequest
        );

        var response = paymentConfirmationService.confirmPayment(
                merchantId,
                paymentId,
                request,
                idempotencyKey
        );

        return ResponseEntity.ok(
                paymentDtoMapper.toConfirmResponse(response)
        );
    }

    @Override
    public ResponseEntity<CancelPaymentResponse> cancelPayment(
            UUID paymentId,
            String xCorrelationId
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        var response = paymentCancellationService.cancelPayment(
                merchantId,
                paymentId
        );

        return ResponseEntity.ok(
                paymentDtoMapper.toCancelResponse(response)
        );
    }

    @Override
    public ResponseEntity<PaymentHistoryResponse> getPayment(
            UUID paymentId,
            String xCorrelationId
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        var response = paymentHistoryService.getPayment(
                merchantId,
                paymentId
        );

        return ResponseEntity.ok(
                paymentDtoMapper.toHistoryResponse(response)
        );
    }

    @Override
    public ResponseEntity<PaymentHistoryPage> getPaymentHistory(
            String xCorrelationId,
            PaymentStatus status,
            OffsetDateTime fromDate,
            OffsetDateTime toDate,
            BigDecimal minAmount,
            BigDecimal maxAmount,
            Integer page,
            Integer size,
            String sort,
            String sortBy,
            String sortDirection
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        ServletRequestAttributes attributes =
                (ServletRequestAttributes)
                        RequestContextHolder.currentRequestAttributes();

        HttpServletRequest request = attributes.getRequest();

        String[] sortValues = request.getParameterValues("sort");

        if (sortValues != null && sortValues.length > 1) {
            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_FILTER",
                    "Only one sort parameter is allowed."
            );
        }

        // Canonical sorting takes precedence over legacy parameters.
        if (sort != null) {
            String[] parts = sort.split(",", -1);

            if (parts.length != 2) {
                throw new PaymentException(
                        HttpStatus.BAD_REQUEST,
                        "INVALID_FILTER",
                        "Sort must use field,direction format."
                );
            }

            sortBy = parts[0];
            sortDirection = parts[1];
        }

        var response = paymentHistoryService.getPaymentHistory(
                merchantId,
                paymentDtoMapper.toDomainStatus(status),
                paymentDtoMapper.toInstant(fromDate),
                paymentDtoMapper.toInstant(toDate),
                minAmount,
                maxAmount,
                page,
                size,
                sortBy,
                sortDirection
        );

        return ResponseEntity.ok(
                paymentDtoMapper.toHistoryPage(response)
        );
    }

    @Override
    public ResponseEntity<RefundResponse> refundPayment(
            UUID paymentId,
            String idempotencyKey,
            RefundRequest refundRequest,
            String xCorrelationId
    ) {
        UUID merchantId = merchantContext.getMerchantId();

        var request = paymentDtoMapper.toRefundRequest(
                refundRequest
        );

        var response = paymentRefundService.refundPayment(
                merchantId,
                paymentId,
                request,
                idempotencyKey
        );

        return ResponseEntity.ok(
                paymentDtoMapper.toRefundResponse(response)
        );
    }
}