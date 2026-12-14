package com.paylite.payments;

import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.fee.CardFeeCalculator;
import com.paylite.payments.fee.FeeCalculatorFactory;
import com.paylite.payments.fee.UpiFeeCalculator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FeeCalculatorTest {

    private final CardFeeCalculator cardCalculator =
            new CardFeeCalculator();

    private final UpiFeeCalculator upiCalculator =
            new UpiFeeCalculator();

    private final FeeCalculatorFactory factory =
            new FeeCalculatorFactory(
                    List.of(cardCalculator, upiCalculator)
            );

    // Verify CARD fees and HALF_UP rounding.
    @ParameterizedTest
    @CsvSource({
            "1000.00, 20.00",
            "100.00, 2.00",
            "0.24, 0.00",
            "0.25, 0.01",
            "123.45, 2.47",
            "1000000.00, 20000.00"
    })
    void shouldCalculateCardFee(
            String amount,
            String expectedFee
    ) {

        BigDecimal actual = cardCalculator.calculate(
                new BigDecimal(amount)
        );

        assertEquals(new BigDecimal(expectedFee), actual);
    }

    // Verify UPI fees and HALF_UP rounding.
    @ParameterizedTest
    @CsvSource({
            "1000.00, 5.00",
            "100.00, 0.50",
            "0.99, 0.00",
            "1.00, 0.01",
            "123.45, 0.62",
            "1000000.00, 5000.00"
    })
    void shouldCalculateUpiFee(
            String amount,
            String expectedFee
    ) {

        BigDecimal actual = upiCalculator.calculate(
                new BigDecimal(amount)
        );

        assertEquals(new BigDecimal(expectedFee), actual);
    }

    // Verify that the factory selects the CARD strategy.
    @Test
    void shouldReturnCardCalculator() {

        assertSame(
                cardCalculator,
                factory.getCalculator("CARD")
        );
    }

    // Verify that the factory selects the UPI strategy.
    @Test
    void shouldReturnUpiCalculator() {

        assertSame(
                upiCalculator,
                factory.getCalculator("UPI")
        );
    }

    // Reject unsupported payment methods.
    @Test
    void shouldRejectUnsupportedPaymentMethod() {

        assertThrows(
                PaymentException.class,
                () -> factory.getCalculator("CASH")
        );
    }

    // Prevent duplicate strategies in the factory.
    @Test
    void shouldRejectDuplicateCalculators() {

        assertThrows(
                IllegalStateException.class,
                () -> new FeeCalculatorFactory(
                        List.of(
                                cardCalculator,
                                new CardFeeCalculator()
                        )
                )
        );
    }
}