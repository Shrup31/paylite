package com.paylite.payments.integration.ledger;

import java.math.BigDecimal;
import java.util.UUID;

// Defines the contract for Ledger communication.
public interface LedgerClient {

    UUID capture(
            UUID paymentId,
            UUID merchantId,
            String currency,
            BigDecimal gross,
            BigDecimal fee,
            BigDecimal net
    );

    UUID refund(
            UUID refundId,
            UUID paymentId,
            UUID merchantId,
            String currency,
            BigDecimal gross,
            BigDecimal fee,
            BigDecimal net
    );
}