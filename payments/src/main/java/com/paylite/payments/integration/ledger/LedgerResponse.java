package com.paylite.payments.integration.ledger;

import java.util.UUID;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

// Maps the required fields from the Ledger response.
@JsonIgnoreProperties(ignoreUnknown = true)
public record LedgerResponse(UUID transactionId, boolean idempotentReplay) {
}