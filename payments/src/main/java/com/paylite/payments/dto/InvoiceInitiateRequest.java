package com.paylite.payments.dto;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.UUID;

public record InvoiceInitiateRequest(

        @NotNull
        UUID invoiceId,

        @NotNull
        UUID merchantId,

        @NotBlank
        @Size(max = 100)
        @Pattern(regexp = "^[A-Za-z0-9_-]+$")
        String invoiceNumber,

        @NotNull
        @DecimalMin("0.01")
        @Digits(integer = 15, fraction = 2)
        BigDecimal amount,

        @NotBlank
        @Pattern(regexp = "INR|USD")
        String currency,

        @NotBlank
        @Pattern(regexp = "CARD|UPI")
        String method

) {
}