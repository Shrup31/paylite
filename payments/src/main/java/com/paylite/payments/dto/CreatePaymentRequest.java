package com.paylite.payments.dto;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;

public class CreatePaymentRequest {

    @NotNull
    @DecimalMin(value="0.00", inclusive = false)
    private BigDecimal amount;

    @NotBlank
    @Pattern(regexp = "INR|USD")
    private String currency;

    @NotBlank
    @Pattern(regexp = "CARD|UPI")
    private String method;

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
