package com.paylite.payments.service;

import com.paylite.payments.entity.IdempotencyKey;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.repository.PaymentRepository;
import com.paylite.payments.repository.RefundRepository;
import com.paylite.payments.util.RequestFingerprint;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;
import java.util.UUID;

@Service
public class RefundReservationService {

    private final PaymentRepository paymentRepository;
    private final RefundRepository refundRepository;
    private final IdempotencyService idempotencyService;

    public RefundReservationService(
            PaymentRepository paymentRepository,
            RefundRepository refundRepository,
            IdempotencyService idempotencyService
    ) {
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
        this.idempotencyService = idempotencyService;
    }

    // Persists the refund reservation before contacting Ledger.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reserveRefund(
            UUID merchantId,
            UUID paymentId,
            BigDecimal amount,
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

        // Validate the requested refund amount.
        if (amount == null
                || amount.signum() <= 0
                || amount.stripTrailingZeros().scale() > 2) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_REFUND_AMOUNT",
                    "Refund amount must be positive with at most two decimal places."
            );
        }

        amount = amount.setScale(2, RoundingMode.UNNECESSARY);

        String fingerprint =
                RequestFingerprint.forRefund(paymentId, amount);

        Optional<IdempotencyKey> existingOperation =
                idempotencyService.findOperation(
                        merchantId,
                        idempotencyKey,
                        IdempotencyOperation.REFUND,
                        fingerprint
                );

        // Reuse the existing reservation for identical retries.
        if (existingOperation.isPresent()) {
            return;
        }

        if (payment.getStatus() != PaymentStatus.CAPTURED
                && payment.getStatus()
                != PaymentStatus.PARTIALLY_REFUNDED) {

            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "INVALID_PAYMENT_STATUS",
                    "Payment is not eligible for a refund."
            );
        }

        // Prevent new refunds while an earlier Ledger result is unresolved.
        if (!idempotencyService.findPendingOperations(
                paymentId,
                IdempotencyOperation.REFUND
        ).isEmpty()) {

            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "REFUND_PENDING",
                    "An earlier refund must be resolved first."
            );
        }

        BigDecimal alreadyRefunded =
                refundRepository.sumRefundedAmount(paymentId);

        BigDecimal remainingAmount =
                payment.getAmount().subtract(alreadyRefunded);

        if (amount.compareTo(remainingAmount) > 0) {

            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "REFUND_AMOUNT_EXCEEDED",
                    "Refund exceeds the remaining refundable amount."
            );
        }

        // Reserve a stable identifier for subsequent Ledger requests.
        idempotencyService.reserveOperation(
                idempotencyKey,
                IdempotencyOperation.REFUND,
                payment,
                fingerprint
        );
    }
}