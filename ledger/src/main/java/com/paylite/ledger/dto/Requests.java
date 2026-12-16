package com.paylite.ledger.dto;

import com.paylite.ledger.enums.Currency;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.UUID;

public final class Requests {
    private Requests() {
    }

    public enum BankName {HDFC, SBI}

    public record CaptureRequest(@NotNull UUID merchantId, @NotNull Currency currency,
                                 @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 2) BigDecimal amount,
                                 @NotNull @DecimalMin("0.00") @Digits(integer = 15, fraction = 2) BigDecimal fee,
                                 @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 2) BigDecimal net,
                                 @Size(max = 255) String description) {
    }

    public record RefundRequest(@NotNull UUID merchantId, @NotNull Currency currency,
                                @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 2) BigDecimal amount,
                                @NotNull @DecimalMin("0.00") @DecimalMax("0.00") @Digits(integer = 15, fraction = 2) BigDecimal fee,
                                @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 2) BigDecimal net,
                                @Size(max = 255) String description) {
    }

    public record PayoutRequest(@NotNull UUID merchantId, @NotNull Currency currency,
                                @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 2) BigDecimal amount,
                                @NotNull BankName bank, @Size(max = 255) String description) {
    }

    public record ReverseRequest(@NotBlank @Size(max = 200) String reason) {
    }

    public record CreateAccountRequest(@NotNull UUID merchantId, @NotNull Currency currency) {
    }
}
