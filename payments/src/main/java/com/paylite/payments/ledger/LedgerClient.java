package com.paylite.payments.ledger;

import java.math.BigDecimal;
import java.util.UUID;

public interface LedgerClient {

    UUID capture(
            UUID paymentId,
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