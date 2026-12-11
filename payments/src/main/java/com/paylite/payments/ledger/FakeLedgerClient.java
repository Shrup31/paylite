package com.paylite.payments.ledger;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Component
//create the FakeLedgerClient bean only when a particular configuration condition is satisfied.
@ConditionalOnProperty(
        name = "paylite.ledger.mode",
        havingValue = "fake",
        matchIfMissing = true
)
public class FakeLedgerClient implements LedgerClient {

    @Override
    public UUID capture(
            UUID paymentId,
            String currency,
            BigDecimal gross,
            BigDecimal fee,
            BigDecimal net
    ) {

        return UUID.nameUUIDFromBytes(
                ("capture:" + paymentId)
                        .getBytes(StandardCharsets.UTF_8)
        );
    }
}