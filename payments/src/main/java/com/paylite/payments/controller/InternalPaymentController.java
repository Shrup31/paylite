package com.paylite.payments.controller;

import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.generated.api.InternalPaymentsApi;
import com.paylite.payments.generated.dto.CreatePaymentResponse;
import com.paylite.payments.generated.dto.InvoiceInitiateRequest;
import com.paylite.payments.generated.dto.InvoicePaymentRequest;
import com.paylite.payments.generated.dto.InvoicePaymentResponse;
import com.paylite.payments.mapper.PaymentDtoMapper;
import com.paylite.payments.service.InvoicePaymentService;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@RestController
public class InternalPaymentController implements InternalPaymentsApi {

    private final InvoicePaymentService invoicePaymentService;
    private final PaymentDtoMapper paymentDtoMapper;
    private final HttpServletRequest httpServletRequest;
    private final String internalToken;

    public InternalPaymentController(
            InvoicePaymentService invoicePaymentService,
            PaymentDtoMapper paymentDtoMapper,
            HttpServletRequest httpServletRequest,
            @Value("${paylite.internal.token:}") String internalToken
    ) {
        this.invoicePaymentService = invoicePaymentService;
        this.paymentDtoMapper = paymentDtoMapper;
        this.httpServletRequest = httpServletRequest;
        this.internalToken = internalToken;
    }

    @Override
    public ResponseEntity<CreatePaymentResponse> initiateInvoicePayment(
            String idempotencyKey,
            InvoiceInitiateRequest invoiceInitiateRequest,
            String xCorrelationId
    ) {
        validateToken();

        var request = paymentDtoMapper.toInvoiceInitiateRequest(
                invoiceInitiateRequest
        );

        var response = invoicePaymentService.initiate(
                request, idempotencyKey
        );

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(paymentDtoMapper.toCreateResponse(response));
    }

    @Override
    public ResponseEntity<InvoicePaymentResponse> confirmInvoicePayment(
            UUID paymentId,
            String idempotencyKey,
            InvoicePaymentRequest invoicePaymentRequest,
            String xCorrelationId
    ) {
        validateToken();

        var request = paymentDtoMapper.toInvoicePaymentRequest(
                invoicePaymentRequest
        );

        var response = invoicePaymentService.confirm(
                paymentId, request, idempotencyKey
        );

        return ResponseEntity.ok(
                paymentDtoMapper.toInvoicePaymentResponse(response)
        );
    }

    @Override
    public ResponseEntity<InvoicePaymentResponse> payInvoice(
            String idempotencyKey,
            InvoicePaymentRequest invoicePaymentRequest,
            String xCorrelationId
    ) {
        validateToken();

        var request = paymentDtoMapper.toInvoicePaymentRequest(
                invoicePaymentRequest
        );

        var response = invoicePaymentService.pay(
                request, idempotencyKey
        );

        return ResponseEntity.ok(
                paymentDtoMapper.toInvoicePaymentResponse(response)
        );
    }

    // Rejects internal requests without a valid shared token.
    private void validateToken() {
        String token = httpServletRequest.getHeader("X-Internal-Token");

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