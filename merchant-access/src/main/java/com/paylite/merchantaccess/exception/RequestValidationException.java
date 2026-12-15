package com.paylite.merchantaccess.exception;

import com.paylite.merchantaccess.enums.ErrorCode;
import org.springframework.http.HttpStatus;

import java.util.Map;

public final class RequestValidationException extends ApiException {

    private final Map<String, String> fieldErrors;

    public RequestValidationException(Map<String, String> fieldErrors) {
        super(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Request validation failed");
        this.fieldErrors = fieldErrors;
    }

    Map<String, String> fieldErrors() {
        return fieldErrors;
    }
}
