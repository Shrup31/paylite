package com.paylite.payments.validation;

import java.time.Year;
import java.time.YearMonth;
import java.time.ZoneOffset;
import org.springframework.stereotype.Component;

// Validates card details before payment authorization.
@Component
public class CardValidator {

    /**
     * Validates the card number using the Luhn algorithm.
     */
    public boolean isValidCardNumber(String number) {
        if (number == null || !number.matches("\\d{13,19}")) {
            return false;
        }

        int sum = 0;
        boolean doubleDigit = false;

        for (int i = number.length() - 1; i >= 0; i--) {
            int digit = number.charAt(i) - '0';
            sum += doubleDigit ? transformDigit(digit) : digit;
            doubleDigit = !doubleDigit;
        }

        return sum % 10 == 0;
    }

    // Transforms every alternate digit for Luhn validation.
    private int transformDigit(int digit) {
        int doubled = digit * 2;
        return doubled > 9 ? doubled - 9 : doubled;
    }

    /**
     * Validates the card expiry month and year.
     */
    public boolean isValidExpiryDate(int month, int year) {

        // Rejects invalid month or year.
        if (month < 1 || month > 12 || year < 2000 || year > Year.MAX_VALUE) {
            return false;
        }

        YearMonth expiryDate = YearMonth.of(year, month);
        YearMonth currentDate = YearMonth.now(ZoneOffset.UTC);

        // A card remains valid until the end of its expiry month.
        return !expiryDate.isBefore(currentDate);
    }
}