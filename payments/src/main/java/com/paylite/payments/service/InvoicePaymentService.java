package com.paylite.payments.service;

import com.paylite.payments.dto.*;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.util.RequestFingerprint;

import jakarta.validation.Validator;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import tools.jackson.databind.ObjectMapper;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class InvoicePaymentService {

    private final PaymentService paymentService;
    private final PaymentConfirmationService confirmationService;
    private final IdempotencyService idempotencyService;
    private final ObjectMapper objectMapper;
    private final Validator validator;

    public InvoicePaymentService(
            PaymentService paymentService,
            PaymentConfirmationService confirmationService,
            IdempotencyService idempotencyService,
            ObjectMapper objectMapper,
            Validator validator
    ) {
        this.paymentService = paymentService;
        this.confirmationService = confirmationService;
        this.idempotencyService = idempotencyService;
        this.objectMapper = objectMapper;
        this.validator = validator;
    }

    // Initiate a payment using the invoice ID as the idempotency key.
    public CreatePaymentResponse initiate(
            InvoiceInitiateRequest request,
            String idempotencyKey
    ) {
        validateKey(request.invoiceId(), idempotencyKey);

        return paymentService.createPayment(
                request.merchantId(),
                buildPaymentRequest(request),
                idempotencyKey
        );
    }

    // Confirm an existing invoice payment without creating another payment.
    public InvoicePaymentResponse confirm(
            UUID paymentId,
            InvoicePaymentRequest request,
            String idempotencyKey
    ) {
        validateKey(request.invoiceId(), idempotencyKey);

        CreatePaymentRequest paymentRequest =
                buildPaymentRequest(toInitiateRequest(request));

        CreatePaymentResponse payment =
                idempotencyService.findExistingResponse(
                        request.merchantId(),
                        idempotencyKey,
                        IdempotencyOperation.INITIATE,
                        RequestFingerprint.forInitiation(paymentRequest),
                        CreatePaymentResponse.class
                ).orElseThrow(() -> new PaymentException(
                        HttpStatus.NOT_FOUND,
                        "INVOICE_PAYMENT_NOT_FOUND",
                        "Invoice payment has not been initiated"
                ));

        if (!payment.getPaymentId().equals(paymentId)) {
            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "INVOICE_PAYMENT_MISMATCH",
                    "Payment does not belong to this invoice"
            );
        }

        return executeConfirmation(
                paymentId,
                request.merchantId(),
                buildConfirmation(request),
                idempotencyKey
        );
    }

    // Initiate and confirm through a single request.
    public InvoicePaymentResponse pay(
            InvoicePaymentRequest request,
            String idempotencyKey
    ) {
        validateKey(request.invoiceId(), idempotencyKey);

        ConfirmPaymentRequest confirmation =
                buildConfirmation(request);

        CreatePaymentResponse payment = initiate(
                toInitiateRequest(request),
                idempotencyKey
        );

        return executeConfirmation(
                payment.getPaymentId(),
                request.merchantId(),
                confirmation,
                idempotencyKey
        );
    }

    // Reuse the existing payment initiation request.
    private CreatePaymentRequest buildPaymentRequest(
            InvoiceInitiateRequest request
    ) {
        CreatePaymentRequest paymentRequest =
                new CreatePaymentRequest();

        paymentRequest.setAmount(request.amount());
        paymentRequest.setCurrency(request.currency());
        paymentRequest.setMethod(request.method());
        paymentRequest.setMerchantReference(request.invoiceNumber());

        validate(paymentRequest);

        return paymentRequest;
    }

    // Reuse the existing payment confirmation workflow.
    private InvoicePaymentResponse executeConfirmation(
            UUID paymentId,
            UUID merchantId,
            ConfirmPaymentRequest request,
            String idempotencyKey
    ) {
        ConfirmPaymentResponse response =
                confirmationService.confirmPayment(
                        merchantId,
                        paymentId,
                        request,
                        idempotencyKey
                );

        return new InvoicePaymentResponse(
                response.getPaymentId(),
                response.getStatus(),
                response.getFailureReason()
        );
    }

    private InvoiceInitiateRequest toInitiateRequest(
            InvoicePaymentRequest request
    ) {
        return new InvoiceInitiateRequest(
                request.invoiceId(),
                request.merchantId(),
                request.invoiceNumber(),
                request.amount(),
                request.currency(),
                request.method()
        );
    }

    // Convert invoice credentials into the existing confirmation DTO.
    private ConfirmPaymentRequest buildConfirmation(
            InvoicePaymentRequest request
    ) {
        Map<String, Object> body = new HashMap<>();

        if ("CARD".equals(request.method())) {

            if (request.upiId() != null) {
                throw invalidCredentials();
            }

            Map<String, Object> card = new HashMap<>();

            card.put("number", request.cardNumber());
            card.put("expiryMonth", request.expiryMonth());
            card.put("expiryYear", request.expiryYear());
            card.put("cvv", request.cvv());

            body.put("card", card);

        } else if ("UPI".equals(request.method())) {

            if (request.cardNumber() != null
                    || request.expiryMonth() != null
                    || request.expiryYear() != null
                    || request.cvv() != null) {
                throw invalidCredentials();
            }

            Map<String, Object> upi = new HashMap<>();
            upi.put("upiId", request.upiId());

            body.put("upi", upi);

        } else {
            throw invalidCredentials();
        }

        ConfirmPaymentRequest confirmation;

        try {
            confirmation = objectMapper.convertValue(
                    body,
                    ConfirmPaymentRequest.class
            );
        } catch (RuntimeException exception) {
            throw invalidCredentials();
        }

        validate(confirmation);

        return confirmation;
    }

    // Ensure the idempotency key matches the invoice ID.
    private void validateKey(UUID invoiceId, String key) {
        if (invoiceId == null
                || !invoiceId.toString().equals(key)) {
            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency key must match the invoice ID"
            );
        }
    }

    // Validate requests without exposing sensitive values.
    private void validate(Object request) {
        if (!validator.validate(request).isEmpty()) {
            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_PAYMENT_REQUEST",
                    "Invalid payment request"
            );
        }
    }

    private PaymentException invalidCredentials() {
        return new PaymentException(
                HttpStatus.BAD_REQUEST,
                "INVALID_PAYMENT_CREDENTIALS",
                "Invalid payment credentials"
        );
    }
}