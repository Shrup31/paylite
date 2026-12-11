package com.paylite.invoices.dto;

import com.paylite.invoices.domain.InvoiceStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record PublicInvoiceResponse(
        String customerName,
        String currency,
        LocalDate dueDate,
        InvoiceStatus status,
        BigDecimal subtotal,
        BigDecimal taxAmount,
        BigDecimal total,
        BigDecimal totalInr,
        boolean exchangeRateWarning,
        List<PublicInvoiceItemResponse> items) {

    public record PublicInvoiceItemResponse(String itemName, int quantity, BigDecimal unitPrice, BigDecimal lineTotal) {
    }
}
