package com.paylite.payments.dto;

import java.util.UUID;
import java.time.Instant;
import java.math.BigDecimal;
import com.paylite.payments.entity.PaymentStatus;

// Represents payment details returned by the history API.
public record PaymentHistoryResponse(UUID paymentId, String merchantReference, BigDecimal amount, String currency,
                                     String method, PaymentStatus status, BigDecimal fee, Instant createdAt,
                                     UUID merchantId, String failureReason, String cardLastFour, Instant updatedAt) {
}