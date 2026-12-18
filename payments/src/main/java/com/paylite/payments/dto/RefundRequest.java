package com.paylite.payments.dto;

import java.math.BigDecimal;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.DecimalMin;

public record RefundRequest(

        @NotNull(message = "Refund amount is required.")
        @DecimalMin(value = "0.01", message = "Refund amount must be positive.")
        @Digits(integer = 15, fraction = 2) BigDecimal amount) {
}