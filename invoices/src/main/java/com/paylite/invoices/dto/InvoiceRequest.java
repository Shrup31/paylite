package com.paylite.invoices.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record InvoiceRequest(
        @NotBlank @Size(max = 200) String customerName,
        @NotBlank @Email @Size(max = 320) String customerEmail,
        @NotBlank @Pattern(regexp = "INR|USD") String currency,
        @NotNull LocalDate dueDate,
        @NotNull @Size(min = 1, max = 100) List<@Valid LineItemRequest> items) {

    public record LineItemRequest(
            @NotBlank @Size(max = 200) String itemName,
            @Positive int quantity,
            @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 2) BigDecimal unitPrice) {
    }
}
