package com.paylite.payments.integration.ledger;

import java.math.BigDecimal;
import java.util.UUID;

// Represents the request sent to the Ledger module.
public record LedgerRequest(
        UUID merchantId,
        String currency,
        BigDecimal amount,
        BigDecimal fee,
        BigDecimal net,
        String description
) {
}