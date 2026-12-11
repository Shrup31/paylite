package com.paylite.ledger.strategy;

import com.paylite.ledger.dto.Requests.BankName;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.EntryType;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public final class PostingTypes {
    private PostingTypes() {
    }

    public record PostingLine(UUID accountId, EntryType type, BigDecimal amount) {
    }

    public record PostingPlan(Currency currency, String description, List<PostingLine> lines) {
    }

    public record PostingContext(UUID merchantId, Currency currency, BigDecimal amount, BigDecimal fee, BigDecimal net,
                                 BankName bank, String description) {
    }
}
