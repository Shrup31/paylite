package com.paylite.payments.dto;

import java.util.UUID;
import java.time.Instant;
import java.math.BigDecimal;
import com.paylite.payments.entity.PaymentStatus;

public record RefundResponse(UUID refundId, UUID paymentId, BigDecimal amount, String currency, BigDecimal fee,
                             BigDecimal netAmount, BigDecimal totalRefundedAmount, BigDecimal remainingRefundableAmount,
                             PaymentStatus paymentStatus, Instant createdAt) {
}