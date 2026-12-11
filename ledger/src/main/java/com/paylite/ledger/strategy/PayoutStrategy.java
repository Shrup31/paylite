package com.paylite.ledger.strategy;

import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.EntryType;
import com.paylite.ledger.enums.TransactionType;
import com.paylite.ledger.service.AccountService;
import com.paylite.ledger.strategy.PostingTypes.PostingContext;
import com.paylite.ledger.strategy.PostingTypes.PostingLine;
import com.paylite.ledger.strategy.PostingTypes.PostingPlan;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class PayoutStrategy implements PostingStrategy {
    private final AccountService accounts;

    public TransactionType type() {
        return TransactionType.PAYOUT;
    }

    public PostingPlan plan(PostingContext c) {
        Account m = accounts.merchantAccount(c.merchantId(), c.currency()), bank = accounts.bankAccount(c.bank(), c.currency());
        return new PostingPlan(c.currency(), c.description(), List.of(new PostingLine(m.getId(), EntryType.DEBIT, c.amount()), new PostingLine(bank.getId(), EntryType.CREDIT, c.amount())));
    }
}
