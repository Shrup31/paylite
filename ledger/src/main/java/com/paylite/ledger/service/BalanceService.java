package com.paylite.ledger.service;

import com.paylite.ledger.config.Money;
import com.paylite.ledger.dto.Responses.BalanceResponse;
import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.EntryType;
import com.paylite.ledger.enums.NormalBalance;
import com.paylite.ledger.repository.JournalEntryRepository;
import com.paylite.ledger.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
//Calculates a balance from journal entries instead of storing a separate balance value in the account table.
@Service
@RequiredArgsConstructor
public class BalanceService {
    private final JournalEntryRepository entries;
    private final AccountService accounts;

    public BigDecimal compute(Account a) {
        BigDecimal d = entries.sumByAccountAndType(a.getId(), EntryType.DEBIT), c = entries.sumByAccountAndType(a.getId(), EntryType.CREDIT);
        return Money.of(a.getNormalBalance() == NormalBalance.CREDIT ? c.subtract(d) : d.subtract(c));
    }

    @Transactional(readOnly = true, isolation = Isolation.SERIALIZABLE)
    public BalanceResponse getBalance(UUID id, CurrentUser u) {
        Account a = accounts.getForUser(id, u);
        return new BalanceResponse(a.getId(), a.getCurrency(), a.getNormalBalance(), compute(a), Instant.now());
    }
}
