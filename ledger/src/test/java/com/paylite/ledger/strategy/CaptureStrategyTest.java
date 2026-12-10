package com.paylite.ledger.strategy;

import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.NormalBalance;
import com.paylite.ledger.service.AccountService;
import com.paylite.ledger.strategy.PostingTypes.PostingContext;
import com.paylite.ledger.strategy.PostingTypes.PostingLine;
import com.paylite.ledger.strategy.PostingTypes.PostingPlan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CaptureStrategyTest {
    @Mock
    AccountService accounts;

    private static Account account(AccountType type) {
        Account a = new Account(null, type.name(), type, type == AccountType.PLATFORM_FEE_INCOME ? NormalBalance.CREDIT : NormalBalance.DEBIT, Currency.INR);
        ReflectionTestUtils.setField(a, "id", UUID.randomUUID());
        return a;
    }

    @Test
    void capture_splits_gross_into_net_and_fee() {
        UUID merchant = UUID.randomUUID();
        Account clearing = account(AccountType.CUSTOMER_CLEARING), fee = account(AccountType.PLATFORM_FEE_INCOME), payable = account(AccountType.MERCHANT_PAYABLE);
        when(accounts.platformAccount(AccountType.CUSTOMER_CLEARING, Currency.INR)).thenReturn(clearing);
        when(accounts.platformAccount(AccountType.PLATFORM_FEE_INCOME, Currency.INR)).thenReturn(fee);
        when(accounts.createMerchantAccount(merchant, Currency.INR)).thenReturn(payable);
        PostingPlan plan = new CaptureStrategy(accounts).plan(new PostingContext(merchant, Currency.INR, new BigDecimal("1000.00"), new BigDecimal("20.00"), new BigDecimal("980.00"), null, "test"));
        assertThat(plan.lines()).hasSize(3);
        assertThat(plan.lines()).extracting(PostingLine::amount).containsExactlyInAnyOrder(new BigDecimal("1000.00"), new BigDecimal("980.00"), new BigDecimal("20.00"));
    }
}
