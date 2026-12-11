package com.paylite.ledger.exception;

import org.springframework.http.HttpStatus;

import java.util.UUID;

public class TransactionNotFoundException extends LedgerException {
    public TransactionNotFoundException(UUID id) {
        super(HttpStatus.NOT_FOUND, "TRANSACTION_NOT_FOUND", "No transaction " + id);
    }
}
