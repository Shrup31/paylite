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
}