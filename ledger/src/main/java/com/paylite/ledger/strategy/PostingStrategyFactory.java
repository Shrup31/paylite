package com.paylite.ledger.strategy;

import com.paylite.ledger.enums.TransactionType;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

@Component
public class PostingStrategyFactory {
    private final Map<TransactionType, PostingStrategy> strategies = new EnumMap<>(TransactionType.class);

    public PostingStrategyFactory(List<PostingStrategy> all) {
        all.forEach(s -> strategies.put(s.type(), s));
    }

    public PostingStrategy forType(TransactionType t) {
        PostingStrategy s = strategies.get(t);
        if (s == null) throw new IllegalArgumentException("No strategy for " + t);
        return s;
    }
}
