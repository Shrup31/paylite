package com.paylite.payments.dto;

import com.paylite.payments.entity.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;


 //Represents the result of a payment confirmation.
public class ConfirmPaymentResponse {

    private UUID paymentId;
    private PaymentStatus status;
    private BigDecimal amount;
    private String currency;
    private String method;
    private String merchantReference;
    private BigDecimal fee;
    private BigDecimal netAmount;
    private String failureReason;
    private Instant confirmedAt;

    public ConfirmPaymentResponse() {
        // Required for JSON deserialization.
    }

    public ConfirmPaymentResponse(
            UUID paymentId,
            PaymentStatus status,
            BigDecimal amount,
            String currency,
            String method,
            String merchantReference,
            BigDecimal fee,
            BigDecimal netAmount,
            String failureReason,
            Instant confirmedAt
    ) {
        this.paymentId = paymentId;
        this.status = status;
        this.amount = amount;
        this.currency = currency;
        this.method = method;
        this.merchantReference = merchantReference;
        this.fee = fee;
        this.netAmount = netAmount;
        this.failureReason = failureReason;
        this.confirmedAt = confirmedAt;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public String getMethod() {
        return method;
    }

    public String getMerchantReference() {
        return merchantReference;
    }

    public BigDecimal getFee() {
        return fee;
    }

    public BigDecimal getNetAmount() {
        return netAmount;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public Instant getConfirmedAt() {
        return confirmedAt;
    }
}