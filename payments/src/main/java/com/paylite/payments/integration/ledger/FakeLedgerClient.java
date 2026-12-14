package com.paylite.payments.integration.ledger;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Component
@ConditionalOnProperty(
        name = "paylite.ledger.mode",
        havingValue = "fake",
        matchIfMissing = true
)
public class FakeLedgerClient implements LedgerClient {

    @Override
    public UUID capture(
            UUID paymentId,
            UUID merchantId,
            String currency,
            BigDecimal gross,
            BigDecimal fee,
            BigDecimal net
    ) {
        // Generate a deterministic reference for each capture.
        return UUID.nameUUIDFromBytes(
                ("capture:" + paymentId)
                        .getBytes(StandardCharsets.UTF_8)
        );
    }

    @Override
    public UUID refund(
            UUID refundId,
            UUID paymentId,
            UUID merchantId,
            String currency,
            BigDecimal gross,
            BigDecimal fee,
            BigDecimal net
    ) {
        // Generate a deterministic reference for each refund.
        return UUID.nameUUIDFromBytes(
                ("refund:" + refundId)
                        .getBytes(StandardCharsets.UTF_8)
        );
    }
}