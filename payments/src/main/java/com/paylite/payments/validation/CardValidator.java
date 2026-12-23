package com.paylite.payments.validation;

import java.time.Year;
import java.time.Clock;
import java.time.YearMonth;
import org.springframework.stereotype.Component;

//Validates card details before payment authorization.
@Component
public class CardValidator {
    private final Clock clock;

    public CardValidator(Clock clock) {
        this.clock = clock;
    }

    /**
     * Card number validation using Luhn Algo.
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

    ;

    //helper method
    private int transformDigit(int digit) {
        int doubled = digit * 2;
        return doubled > 9 ? doubled - 9 : doubled;
    }

    /**
     * Card Expiry month validation.
     */
    public boolean isValidExpiryDate(int month, int year) {
        //Rejects invalid month or year
        if (month < 1 || month > 12 || year < 2000 || year > Year.MAX_VALUE) {
            return false;
        }

        YearMonth expiryDate = YearMonth.of(year, month);
        YearMonth currentDate = YearMonth.now(clock);

        //A card remains valid till its expiry month
        return !expiryDate.isBefore(currentDate);
    }

}
