package com.paylite.payments.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public class UpiPaymentRequest {

    // Ensures the UPI ID is provided and not blank.
    @NotBlank(message = "UPI ID is required")

    // Validates the required name@bank format.
    @Pattern(
            regexp = "^[a-zA-Z0-9._-]+@[a-zA-Z0-9]+$",
            message = "Invalid UPI ID format"
    )
    private String upiId;

    public String getUpiId() {
        return upiId;
    }

    public void setUpiId(String upiId) {
        this.upiId = upiId;
    }
}