package com.paylite.payments.dto;

import com.paylite.payments.entity.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record RefundResponse(
        UUID refundId,
        UUID paymentId,
        BigDecimal amount,
        String currency,
        BigDecimal fee,
        BigDecimal netAmount,
        BigDecimal totalRefundedAmount,
        BigDecimal remainingRefundableAmount,
        PaymentStatus paymentStatus,
        Instant createdAt
) {
}