package com.paylite.payments.service;

import com.paylite.payments.dto.ConfirmPaymentRequest;
import com.paylite.payments.dto.ConfirmPaymentResponse;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class PaymentConfirmationService {

    private final PaymentAuthorizationService authorizationService;
    private final PaymentCaptureService captureService;

    public PaymentConfirmationService(
            PaymentAuthorizationService authorizationService,
            PaymentCaptureService captureService
    ) {
        this.authorizationService = authorizationService;
        this.captureService = captureService;
    }

    // Coordinates authorization and capture as independent transactions.
    public ConfirmPaymentResponse confirmPayment(
            UUID merchantId,
            UUID paymentId,
            ConfirmPaymentRequest request,
            String idempotencyKey
    ) {

        authorizationService.authorizePayment(
                merchantId,
                paymentId,
                request,
                idempotencyKey
        );

        return captureService.capturePayment(
                merchantId,
                paymentId,
                idempotencyKey
        );
    }
}