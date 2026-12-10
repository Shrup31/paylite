package com.paylite.invoices.service;

import com.paylite.invoices.domain.InvoiceItem;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

@Component
public class InvoicePricingCalculator {

    public static final int MONEY_SCALE = 2;
    public static final RoundingMode ROUNDING_MODE = RoundingMode.HALF_UP;

    public Totals calculate(List<InvoiceItem> items, BigDecimal taxRate) {
        BigDecimal subtotal = items.stream()
                .map(InvoiceItem::getLineTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(MONEY_SCALE, ROUNDING_MODE);
        BigDecimal taxAmount = subtotal.multiply(taxRate).setScale(MONEY_SCALE, ROUNDING_MODE);
        BigDecimal total = subtotal.add(taxAmount).setScale(MONEY_SCALE, ROUNDING_MODE);
        return new Totals(subtotal, taxRate, taxAmount, total);
    }

    public record Totals(BigDecimal subtotal, BigDecimal taxRate, BigDecimal taxAmount, BigDecimal total) {
    }
}
