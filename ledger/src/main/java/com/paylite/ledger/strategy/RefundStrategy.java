package com.paylite.ledger.strategy;

import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.EntryType;
import com.paylite.ledger.enums.TransactionType;
import com.paylite.ledger.exception.LedgerException;
import com.paylite.ledger.exception.UnbalancedTransactionException;
import com.paylite.ledger.service.AccountService;
import com.paylite.ledger.strategy.PostingTypes.PostingContext;
import com.paylite.ledger.strategy.PostingTypes.PostingLine;
import com.paylite.ledger.strategy.PostingTypes.PostingPlan;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class RefundStrategy implements PostingStrategy {
    private final AccountService accounts;

    public TransactionType type() {
        return TransactionType.REFUND;
    }

    public PostingPlan plan(PostingContext c) {
        if (c.merchantId() == null || c.currency() == null || c.fee() == null || c.fee().signum() != 0
                || c.amount() == null || c.amount().signum() <= 0 || c.net() == null || c.net().signum() <= 0
                || c.amount().stripTrailingZeros().scale() > 2 || c.amount().precision() - c.amount().scale() > 15) {
            throw new LedgerException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Invalid refund");
        }
        if (c.net().compareTo(c.amount()) != 0) {
            throw new UnbalancedTransactionException(c.net(), c.amount());
        }
        Account clearing = accounts.platformAccount(AccountType.CUSTOMER_CLEARING, c.currency());
        Account merchant = accounts.merchantAccount(c.merchantId(), c.currency());
        return new PostingPlan(c.currency(), c.description(), List.of(
                new PostingLine(merchant.getId(), EntryType.DEBIT, c.amount()),
                new PostingLine(clearing.getId(), EntryType.CREDIT, c.amount())
        ));
    }
}
