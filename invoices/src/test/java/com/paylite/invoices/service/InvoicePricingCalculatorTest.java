package com.paylite.invoices.service;

import com.paylite.invoices.domain.InvoiceItem;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class InvoicePricingCalculatorTest {

    private final InvoicePricingCalculator calculator = new InvoicePricingCalculator();

    @ParameterizedTest
    @CsvSource({
            "100.00, 18.00, 118.00",
            "0.01, 0.00, 0.01",
            "0.05, 0.01, 0.06",
            "0.06, 0.01, 0.07",
            "0.08, 0.01, 0.09",
            "0.09, 0.02, 0.11",
            "1.25, 0.23, 1.48",
            "10.10, 1.82, 11.92",
            "999.99, 180.00, 1179.99",
            "1234.56, 222.22, 1456.78"
    })
    void calculatesTaxAndGrandTotalWithHalfUpAtTwoDecimals(String subtotal, String expectedTax,
                                                            String expectedTotal) {
        InvoiceItem item = new InvoiceItem("Test item", 1, new BigDecimal(subtotal));

        InvoicePricingCalculator.Totals totals = calculator.calculate(List.of(item), new BigDecimal("0.18"));

        assertThat(totals.subtotal()).isEqualByComparingTo(subtotal);
        assertThat(totals.taxAmount()).isEqualByComparingTo(expectedTax);
        assertThat(totals.total()).isEqualByComparingTo(expectedTotal);
    }

    @ParameterizedTest
    @CsvSource({
            "2, 19.99, 39.98",
            "3, 0.10, 0.30",
            "5, 12.35, 61.75"
    })
    void calculatesEachLineTotalFromQuantity(String quantity, String unitPrice, String expectedLineTotal) {
        InvoiceItem item = new InvoiceItem("Test item", Integer.parseInt(quantity), new BigDecimal(unitPrice));

        assertThat(item.getLineTotal()).isEqualByComparingTo(expectedLineTotal);
    }
}
