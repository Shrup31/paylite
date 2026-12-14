package com.paylite.payments.dto;

import com.paylite.payments.entity.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

// Represents payment details returned by the history API.
public record PaymentHistoryResponse(
        UUID paymentId,
        String merchantReference,
        BigDecimal amount,
        String currency,
        String method,
        PaymentStatus status,
        BigDecimal fee,
        Instant createdAt,
        UUID merchantId,
        String failureReason,
        String cardLastFour,
        Instant updatedAt
) {
}