package com.paylite.ledger.exception;

import org.springframework.http.HttpStatus;

public class CurrencyMismatchException extends LedgerException {
    public CurrencyMismatchException(String m) {
        super(HttpStatus.BAD_REQUEST, "CURRENCY_MISMATCH", m);
    }
}
