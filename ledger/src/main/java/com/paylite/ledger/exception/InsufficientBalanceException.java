package com.paylite.ledger.exception;

import org.springframework.http.HttpStatus;

public class InsufficientBalanceException extends LedgerException {
    public InsufficientBalanceException(String m) {
        super(HttpStatus.UNPROCESSABLE_ENTITY, "INSUFFICIENT_BALANCE", m);
    }
}
