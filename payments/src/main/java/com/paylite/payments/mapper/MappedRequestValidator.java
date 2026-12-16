package com.paylite.payments.mapper;

import com.paylite.payments.dto.*;
import com.paylite.payments.exception.PaymentException;
import jakarta.validation.Validator;
import org.mapstruct.AfterMapping;
import org.mapstruct.MappingTarget;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class MappedRequestValidator {

    private final Validator validator;

    public MappedRequestValidator(Validator validator) {
        this.validator = validator;
    }

    @AfterMapping
    public void validateCreateRequest(
            @MappingTarget CreatePaymentRequest request
    ) {
        validate(request);
    }

    @AfterMapping
    public void validateConfirmRequest(
            @MappingTarget ConfirmPaymentRequest request
    ) {
        validate(request);
    }

    @AfterMapping
    public void validateRefundRequest(
            @MappingTarget RefundRequest request
    ) {
        validate(request);
    }

    @AfterMapping
    public void validateInvoiceInitiateRequest(
            @MappingTarget InvoiceInitiateRequest request
    ) {
        validate(request);
    }

    @AfterMapping
    public void validateInvoicePaymentRequest(
            @MappingTarget InvoicePaymentRequest request
    ) {
        validate(request);
    }

    // Rejects mapped requests that violate existing validation constraints.
    private void validate(Object request) {
        if (!validator.validate(request).isEmpty()) {
            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_FAILED",
                    "One or more request fields are invalid."
            );
        }
    }
}