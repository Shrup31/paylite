package com.paylite.ledger.service;

import com.paylite.ledger.config.Money;
import com.paylite.ledger.dto.Responses.DailySummaryResponse;
import com.paylite.ledger.dto.Responses.TrialBalanceLine;
import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.EntryType;
import com.paylite.ledger.enums.TransactionType;
import com.paylite.ledger.repository.JournalEntryRepository;
import com.paylite.ledger.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ReportService {
    private final AccountService accounts;
    private final JournalEntryRepository entries;
//Retrieves a merchant's activity for a particular currency and UTC date.
    @Transactional(readOnly = true, isolation = Isolation.SERIALIZABLE)
    public DailySummaryResponse dailySummary(UUID mId, Currency c, LocalDate date, CurrentUser u) {
        if (!u.isPlatformAdmin() && !u.ownsMerchant(mId)) throw new AccessDeniedException("Not your merchant");
        Account m = accounts.merchantAccount(mId, c);
        Instant f = date.atStartOfDay(ZoneOffset.UTC).toInstant(), to = date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        BigDecimal captured = entries.sumForMerchantTransactions(m.getId(), AccountType.CUSTOMER_CLEARING, EntryType.DEBIT, TransactionType.CAPTURE, c, f, to), fees = entries.sumForMerchantTransactions(m.getId(), AccountType.PLATFORM_FEE_INCOME, EntryType.CREDIT, TransactionType.CAPTURE, c, f, to), refunds = entries.sumForMerchantTransactions(m.getId(), AccountType.CUSTOMER_CLEARING, EntryType.CREDIT, TransactionType.REFUND, c, f, to), payouts = entries.sumForMerchantTransactions(m.getId(), AccountType.PLATFORM_BANK, EntryType.CREDIT, TransactionType.PAYOUT, c, f, to), net = entries.sumForAccountInRange(m.getId(), EntryType.CREDIT, f, to).subtract(entries.sumForAccountInRange(m.getId(), EntryType.DEBIT, f, to));
        return new DailySummaryResponse(mId, c, date, Money.of(captured), Money.of(fees), Money.of(refunds), Money.of(payouts), Money.of(net));
    }
//This report verifies the overall equality of journal debit and credit totals.
    @Transactional(readOnly = true, isolation = Isolation.SERIALIZABLE)
    public List<TrialBalanceLine> trialBalance() {
        return Arrays.stream(Currency.values()).map(c -> {
            BigDecimal d = entries.sumAllByTypeAndCurrency(EntryType.DEBIT, c), cr = entries.sumAllByTypeAndCurrency(EntryType.CREDIT, c);
            return new TrialBalanceLine(c, Money.of(d), Money.of(cr), d.compareTo(cr) == 0);
        }).toList();
    }
}
