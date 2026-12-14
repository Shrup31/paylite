package com.paylite.payments.integration.ledger;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.UUID;

// Maps the required fields from the Ledger response.
@JsonIgnoreProperties(ignoreUnknown = true)
public record LedgerResponse(
        UUID transactionId,
        boolean idempotentReplay
) {
}