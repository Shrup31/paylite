package com.paylite.payments.exception;

import org.springframework.http.HttpStatus;

//Represents a payment-related business exception.

public class PaymentException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public PaymentException(
            HttpStatus status,
            String code,
            String message
    ) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}