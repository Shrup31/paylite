package com.paylite.payments.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record RefundHistoryResponse(UUID refundId, UUID paymentId, BigDecimal amount, String currency,
                                    BigDecimal fee, BigDecimal netAmount, Instant createdAt) {

}