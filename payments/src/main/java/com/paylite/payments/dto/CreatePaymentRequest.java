package com.paylite.payments.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

public class CreatePaymentRequest {

  // Validate positive monetary amounts with two decimal places.
  @NotNull
  @DecimalMin("0.01")
  @Digits(integer = 15, fraction = 2)
  private BigDecimal amount;

  // Restrict supported currencies.
  @NotBlank
  @Pattern(regexp = "INR|USD")
  private String currency;

  // Restrict supported payment methods.
  @NotBlank
  @Pattern(regexp = "CARD|UPI")
  private String method;

  // Validate the merchant reference.
  @NotBlank
  @Pattern(regexp = "^[A-Za-z0-9_-]+$")
  @Size(max = 100)
  private String merchantReference;

  public BigDecimal getAmount() {
    return amount;
  }

  public void setAmount(BigDecimal amount) {
    this.amount = amount;
  }

  public String getCurrency() {
    return currency;
  }

  public void setCurrency(String currency) {
    this.currency = currency;
  }

  public String getMethod() {
    return method;
  }

  public void setMethod(String method) {
    this.method = method;
  }

  public String getMerchantReference() {
    return merchantReference;
  }

  public void setMerchantReference(String merchantReference) {
    this.merchantReference = merchantReference;
  }
}