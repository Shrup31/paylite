package com.paylite.ledger.exception;

import org.springframework.http.HttpStatus;

public class AccountNotFoundException extends LedgerException {
    public AccountNotFoundException(String m) {
        super(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", m);
    }
}
