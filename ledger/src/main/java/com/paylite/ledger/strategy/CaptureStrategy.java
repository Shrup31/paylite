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
public class CaptureStrategy implements PostingStrategy {
    private final AccountService accounts;

    public TransactionType type() {
        return TransactionType.CAPTURE;
    }

    public PostingPlan plan(PostingContext c) {
        BigDecimal expectedCredit = c.net().add(c.fee());
        if (c.amount().compareTo(expectedCredit) != 0 || c.amount().signum() <= 0) {
            throw new UnbalancedTransactionException(c.amount(), expectedCredit);
        }
        Account clearing = accounts.platformAccount(AccountType.CUSTOMER_CLEARING, c.currency()), fee = accounts.platformAccount(AccountType.PLATFORM_FEE_INCOME, c.currency()), m = accounts.createMerchantAccount(c.merchantId(), c.currency());
        List<PostingLine> l = new ArrayList<>();
        l.add(new PostingLine(clearing.getId(), EntryType.DEBIT, c.amount()));
        l.add(new PostingLine(m.getId(), EntryType.CREDIT, c.net()));
        if (c.fee().signum() > 0) l.add(new PostingLine(fee.getId(), EntryType.CREDIT, c.fee()));
        return new PostingPlan(c.currency(), c.description(), l);
    }
}
