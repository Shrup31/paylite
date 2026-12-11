package com.paylite.ledger.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public class LedgerException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public LedgerException(HttpStatus s, String c, String m) {
        super(m);
        status = s;
        code = c;
    }

    public static LedgerException idempotencyKeyReused() {
        return new LedgerException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                "Idempotency key was already used for a different request");
    }
}
