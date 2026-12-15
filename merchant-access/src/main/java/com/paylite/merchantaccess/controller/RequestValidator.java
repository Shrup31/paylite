package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.exception.RequestValidationException;
import jakarta.validation.Validator;
import org.springframework.stereotype.Component;

import java.util.TreeMap;

/** Validate the normalized service input after MVC has bound and validated the raw generated DTO. */
@Component
final class RequestValidator {

    private final Validator validator;

    RequestValidator(Validator validator) {
        this.validator = validator;
    }

    <T> T validate(T input) {
        var violations = validator.validate(input);
        if (!violations.isEmpty()) {
            var errors = new TreeMap<String, String>();
            violations.forEach(v -> errors.putIfAbsent(v.getPropertyPath().toString(), v.getMessage()));
            throw new RequestValidationException(errors);
        }
        return input;
    }
}
