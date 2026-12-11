package com.paylite.ledger.exception;

import org.springframework.http.HttpStatus;

import java.util.UUID;

public class AlreadyReversedException extends LedgerException {
    public AlreadyReversedException(UUID id) {
        super(HttpStatus.CONFLICT, "ALREADY_REVERSED", "Transaction " + id + " is already reversed or is itself a reversal");
    }
}
