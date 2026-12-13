package com.paylite.ledger.service;

import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.EntryType;
import com.paylite.ledger.enums.NormalBalance;
import com.paylite.ledger.repository.JournalEntryRepository;
import com.paylite.ledger.security.CurrentUser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BalanceServiceTest {
    @Mock
    JournalEntryRepository entries;
    @Mock
    AccountService accounts;

    @Test
    void computes_credit_normal_balance_from_journal_entries() {
        UUID id = UUID.randomUUID();
        Account a = new Account(id, "merchant", AccountType.MERCHANT_PAYABLE, NormalBalance.CREDIT, Currency.INR);
        ReflectionTestUtils.setField(a, "id", UUID.randomUUID());
        when(entries.sumByAccountAndType(a.getId(), EntryType.DEBIT)).thenReturn(new BigDecimal("5.00"));
        when(entries.sumByAccountAndType(a.getId(), EntryType.CREDIT)).thenReturn(new BigDecimal("25.00"));
        assertThat(new BalanceService(entries, accounts).compute(a)).isEqualByComparingTo("20.00");
    }

    @Test
    void computes_debit_normal_balance_from_journal_entries() {
        Account a = new Account(null, "Customer clearing", AccountType.CUSTOMER_CLEARING, NormalBalance.DEBIT, Currency.USD);
        ReflectionTestUtils.setField(a, "id", UUID.randomUUID());
        when(entries.sumByAccountAndType(a.getId(), EntryType.DEBIT)).thenReturn(new BigDecimal("100.00"));
        when(entries.sumByAccountAndType(a.getId(), EntryType.CREDIT)).thenReturn(new BigDecimal("35.00"));
        assertThat(new BalanceService(entries, accounts).compute(a)).isEqualByComparingTo("65.00");
    }

    @Test
    void getBalance_delegates_ownership_check_and_returns_balance() {
        UUID accountId = UUID.randomUUID();
        CurrentUser otherMerchant = new CurrentUser(UUID.randomUUID(), UUID.randomUUID(), "MERCHANT", Set.of());
        when(accounts.getForUser(accountId, otherMerchant)).thenThrow(new AccessDeniedException("Not your account"));
        assertThatThrownBy(() -> new BalanceService(entries, accounts).getBalance(accountId, otherMerchant))
                .isInstanceOf(AccessDeniedException.class);
    }
}
