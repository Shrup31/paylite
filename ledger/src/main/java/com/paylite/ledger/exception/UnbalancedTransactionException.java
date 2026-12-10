package com.paylite.ledger.exception;

import org.springframework.http.HttpStatus;

import java.math.BigDecimal;

public class UnbalancedTransactionException extends LedgerException {
    public UnbalancedTransactionException(BigDecimal d, BigDecimal c) {
        super(HttpStatus.UNPROCESSABLE_ENTITY, "UNBALANCED_TRANSACTION", "Debits " + d + " do not equal credits " + c);
    }
}
