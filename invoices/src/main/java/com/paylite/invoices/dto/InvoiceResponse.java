package com.paylite.invoices.dto;

import com.paylite.invoices.domain.InvoiceStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record InvoiceResponse(
        UUID id,
        String invoiceNumber,
        String customerName,
        String customerEmail,
        String currency,
        LocalDate dueDate,
        InvoiceStatus status,
        BigDecimal subtotal,
        BigDecimal taxRate,
        BigDecimal taxAmount,
        BigDecimal total,
        BigDecimal totalInr,
        boolean exchangeRateWarning,
        String paymentFailureCode,
        UUID paymentId,
        Instant createdAt,
        List<InvoiceItemResponse> items) {

    public record InvoiceItemResponse(String itemName, int quantity, BigDecimal unitPrice, BigDecimal lineTotal) {
    }
}
