package com.paylite.ledger.strategy;

import com.paylite.ledger.enums.TransactionType;
import com.paylite.ledger.strategy.PostingTypes.PostingContext;
import com.paylite.ledger.strategy.PostingTypes.PostingPlan;

public interface PostingStrategy {
    TransactionType type();

    PostingPlan plan(PostingContext c);
}
