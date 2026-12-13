package com.paylite.ledger.strategy;

import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.EntryType;
import com.paylite.ledger.enums.TransactionType;
import com.paylite.ledger.exception.UnbalancedTransactionException;
import com.paylite.ledger.service.AccountService;
import com.paylite.ledger.strategy.PostingTypes.PostingContext;
import com.paylite.ledger.strategy.PostingTypes.PostingLine;
import com.paylite.ledger.strategy.PostingTypes.PostingPlan;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

@Component
@RequiredArgsConstructor
public class RefundStrategy implements PostingStrategy {
    private final AccountService accounts;

    public TransactionType type() {
        return TransactionType.REFUND;
    }

    public PostingPlan plan(PostingContext c) {
        BigDecimal expectedDebit = c.net().add(c.fee());
        if (expectedDebit.compareTo(c.amount()) != 0 || c.amount().signum() <= 0) {
            throw new UnbalancedTransactionException(expectedDebit, c.amount());
        }
        Account clearing = accounts.platformAccount(AccountType.CUSTOMER_CLEARING, c.currency()), fee = accounts.platformAccount(AccountType.PLATFORM_FEE_INCOME, c.currency()), m = accounts.merchantAccount(c.merchantId(), c.currency());
        List<PostingLine> l = new ArrayList<>();
        l.add(new PostingLine(m.getId(), EntryType.DEBIT, c.net()));
        if (c.fee().signum() > 0) l.add(new PostingLine(fee.getId(), EntryType.DEBIT, c.fee()));
        l.add(new PostingLine(clearing.getId(), EntryType.CREDIT, c.amount()));
        return new PostingPlan(c.currency(), c.description(), l);
    }
}
