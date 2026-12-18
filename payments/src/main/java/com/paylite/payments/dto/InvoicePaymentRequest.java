package com.paylite.payments.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;

public record InvoicePaymentRequest(

    @NotNull UUID invoiceId,

    @NotNull UUID merchantId,

    @NotBlank @Size(max = 100) @Pattern(regexp = "^[A-Za-z0-9_-]+$") String invoiceNumber,

    @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 2) BigDecimal amount,

    @NotBlank @Pattern(regexp = "INR|USD") String currency,

    @NotBlank @Pattern(regexp = "CARD|UPI") String method,

    String cardNumber, String expiryMonth, String expiryYear, String cvv, String upiId) {

  /**
   * Prevent sensitive payment credentials from appearing in logs.
   */
  @Override
  public String toString() {
    return "InvoicePaymentRequest[invoiceId=" + invoiceId + ", merchantId=" + merchantId + ", method=" + method
        + "]";
  }
}