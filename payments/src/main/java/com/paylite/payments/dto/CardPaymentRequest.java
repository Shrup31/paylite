package com.paylite.payments.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public class CardPaymentRequest {

  // Ensures the card number is neither null nor blank.
  @NotBlank(message = "Card number is required")
  // Restricts the card number to 13–19 numeric digits.
  @Pattern(regexp = "\\d{13,19}", message = "Invalid card number format")
  private String number;
  //Ensures Not Null
  @NotNull(message = "Expiry month is required")
  @Min(1)
  @Max(12)
  private Integer expiryMonth;

  @NotNull(message = "Expiry year is required")
  @Min(2000)
  private Integer expiryYear;
  // Ensures the CVV is neither null nor blank.
  @NotBlank(message = "CVV is required")
  @Pattern(regexp = "\\d{3,4}", message = "Invalid CVV format")
  private String cvv;

  public String getNumber() {
    return number;
  }

  public Integer getExpiryMonth() {
    return expiryMonth;
  }

  public Integer getExpiryYear() {
    return expiryYear;
  }

  public String getCvv() {
    return cvv;
  }

  public void setNumber(String number) {
    this.number = number;
  }

  public void setExpiryMonth(Integer expiryMonth) {
    this.expiryMonth = expiryMonth;
  }

  public void setExpiryYear(Integer expiryYear) {
    this.expiryYear = expiryYear;
  }

  public void setCvv(String cvv) {
    this.cvv = cvv;
  }
}