package com.paylite.invoices.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.AssertTrue;

public record PayRequest(
        @NotBlank String method,
        @Size(max = 19) String cardNumber,
        @Size(max = 2) String expiryMonth,
        @Size(max = 4) String expiryYear,
        @Size(max = 4) String cvv,
        @Size(max = 255) String upiId) {

    @AssertTrue(message = "Supply card details for CARD or a UPI ID for UPI")
    public boolean isPaymentInstrumentValid() {
        if ("CARD".equals(method)) {
            return cardNumber != null && !cardNumber.isBlank()
                    && expiryMonth != null && !expiryMonth.isBlank()
                    && expiryYear != null && !expiryYear.isBlank()
                    && cvv != null && !cvv.isBlank()
                    && upiId == null;
        }
        if ("UPI".equals(method)) {
            return upiId != null && !upiId.isBlank()
                    && cardNumber == null && expiryMonth == null && expiryYear == null && cvv == null;
        }
        return false;
    }

    @Override
    public String toString() {
        return "PayRequest[method=" + method + "]";
    }
}
