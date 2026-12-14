package com.paylite.payments.service;

import com.paylite.payments.dto.ConfirmPaymentResponse;
import com.paylite.payments.entity.IdempotencyKey;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.integration.ledger.LedgerClient;
import com.paylite.payments.repository.PaymentRepository;
import com.paylite.payments.state.PaymentStateManager;
import com.paylite.payments.util.RequestFingerprint;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
public class PaymentCaptureService {

    private final PaymentRepository paymentRepository;
    private final IdempotencyService idempotencyService;
    private final PaymentStateManager stateManager;
    private final LedgerClient ledgerClient;
    private final Clock clock;

    public PaymentCaptureService(
            PaymentRepository paymentRepository,
            IdempotencyService idempotencyService,
            PaymentStateManager stateManager,
            LedgerClient ledgerClient,
            Clock clock
    ) {
        this.paymentRepository = paymentRepository;
        this.idempotencyService = idempotencyService;
        this.stateManager = stateManager;
        this.ledgerClient = ledgerClient;
        this.clock = clock;
    }

    // Captures an authorized payment in an independent transaction.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ConfirmPaymentResponse capturePayment(
            UUID merchantId,
            UUID paymentId,
            String idempotencyKey
    ) {

        Payment payment = paymentRepository
                .findByIdAndMerchantIdForUpdate(
                        paymentId,
                        merchantId
                )
                .orElseThrow(() -> new PaymentException(
                        HttpStatus.NOT_FOUND,
                        "PAYMENT_NOT_FOUND",
                        "Payment not found."
                ));

        String fingerprint =
                RequestFingerprint.forConfirmation(paymentId);

        // Return the original response for completed confirmations.
        Optional<ConfirmPaymentResponse> existingResponse =
                idempotencyService.findExistingResponse(
                        merchantId,
                        idempotencyKey,
                        IdempotencyOperation.CONFIRM,
                        fingerprint,
                        ConfirmPaymentResponse.class
                );

        if (existingResponse.isPresent()) {
            return existingResponse.get();
        }

        // Retrieve the reservation created during authorization.
        IdempotencyKey operation = idempotencyService
                .findOperation(
                        merchantId,
                        idempotencyKey,
                        IdempotencyOperation.CONFIRM,
                        fingerprint
                )
                .orElseThrow(() -> new PaymentException(
                        HttpStatus.CONFLICT,
                        "AUTHORIZATION_REQUIRED",
                        "Payment authorization is required."
                ));

        if (!operation.isPending()
                || payment.getStatus() != PaymentStatus.AUTHORIZED) {

            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "INVALID_PAYMENT_STATUS",
                    "Only authorized payments can be captured."
            );
        }

        // Reuse the persisted fee to ensure consistent capture retries.
        BigDecimal amount = payment.getAmount()
                .setScale(2, RoundingMode.UNNECESSARY);

        BigDecimal fee = payment.getFee()
                .setScale(2, RoundingMode.UNNECESSARY);

        BigDecimal netAmount = amount.subtract(fee)
                .setScale(2, RoundingMode.UNNECESSARY);

        // Ledger failures roll back capture without rolling back authorization.
        ledgerClient.capture(
                payment.getId(),
                payment.getMerchantId(),
                payment.getCurrency(),
                amount,
                fee,
                netAmount
        );

        Instant capturedAt = Instant.now(clock);

        // Transition only after successful Ledger communication.
        stateManager.capture(payment);

        paymentRepository.save(payment);

        ConfirmPaymentResponse response =
                new ConfirmPaymentResponse(
                        payment.getId(),
                        payment.getStatus(),
                        amount,
                        payment.getCurrency(),
                        payment.getMethod(),
                        payment.getMerchantReference(),
                        fee,
                        netAmount,
                        null,
                        capturedAt
                );

        idempotencyService.completeOperation(
                operation,
                response,
                HttpStatus.OK.value()
        );

        return response;
    }
}