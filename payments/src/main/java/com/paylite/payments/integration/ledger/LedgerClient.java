package com.paylite.payments.integration.ledger;

import java.util.UUID;
import java.math.BigDecimal;

// Defines the contract for Ledger communication.
public interface LedgerClient {

    UUID capture(UUID paymentId, UUID merchantId, String currency, BigDecimal gross, BigDecimal fee, BigDecimal net);

    UUID refund(UUID refundId, UUID paymentId, UUID merchantId, String currency, BigDecimal gross, BigDecimal fee,
                BigDecimal net);
}