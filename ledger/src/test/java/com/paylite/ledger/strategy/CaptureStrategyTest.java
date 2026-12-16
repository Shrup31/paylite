package com.paylite.ledger.strategy;

import com.paylite.ledger.dto.Requests.BankName;
import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.EntryType;
import com.paylite.ledger.enums.NormalBalance;
import com.paylite.ledger.enums.TransactionType;
import com.paylite.ledger.exception.LedgerException;
import com.paylite.ledger.exception.UnbalancedTransactionException;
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
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CaptureStrategyTest {
    @Mock
    AccountService accounts;

    private static Account account(AccountType type) {
        Account a = new Account(null, type.name(), type, type == AccountType.PLATFORM_FEE_INCOME || type == AccountType.MERCHANT_PAYABLE ? NormalBalance.CREDIT : NormalBalance.DEBIT, Currency.INR);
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
        assertThat(plan.lines()).containsExactlyInAnyOrder(
                new PostingLine(clearing.getId(), EntryType.DEBIT, new BigDecimal("1000.00")),
                new PostingLine(payable.getId(), EntryType.CREDIT, new BigDecimal("980.00")),
                new PostingLine(fee.getId(), EntryType.CREDIT, new BigDecimal("20.00"))
        );
    }

    @Test
    void capture_rejects_unbalanced_amounts_before_creating_account() {
        UUID merchant = UUID.randomUUID();
        assertThatThrownBy(() -> new CaptureStrategy(accounts).plan(new PostingContext(merchant, Currency.INR, new BigDecimal("1000.00"), new BigDecimal("20.00"), new BigDecimal("970.00"), null, "bad")))
                .isInstanceOf(UnbalancedTransactionException.class);
        verifyNoInteractions(accounts);
    }

    @Test
    void refund_credits_full_amount_and_retains_platform_fee() {
        UUID merchant = UUID.randomUUID();
        Account clearing = account(AccountType.CUSTOMER_CLEARING), payable = account(AccountType.MERCHANT_PAYABLE);
        when(accounts.platformAccount(AccountType.CUSTOMER_CLEARING, Currency.INR)).thenReturn(clearing);
        when(accounts.merchantAccount(merchant, Currency.INR)).thenReturn(payable);
        PostingPlan plan = new RefundStrategy(accounts).plan(new PostingContext(merchant, Currency.INR, new BigDecimal("200.00"), BigDecimal.ZERO, new BigDecimal("200.00"), null, "refund"));
        assertThat(plan.lines()).containsExactlyInAnyOrder(
                new PostingLine(payable.getId(), EntryType.DEBIT, new BigDecimal("200.00")),
                new PostingLine(clearing.getId(), EntryType.CREDIT, new BigDecimal("200.00"))
        );
    }

    @Test
    void payout_debits_merchant_and_credits_selected_bank() {
        UUID merchant = UUID.randomUUID();
        Account payable = account(AccountType.MERCHANT_PAYABLE), hdfc = account(AccountType.PLATFORM_BANK);
        when(accounts.merchantAccount(merchant, Currency.INR)).thenReturn(payable);
        when(accounts.bankAccount(BankName.HDFC, Currency.INR)).thenReturn(hdfc);
        PostingPlan plan = new PayoutStrategy(accounts).plan(new PostingContext(merchant, Currency.INR, new BigDecimal("500.00"), BigDecimal.ZERO, new BigDecimal("500.00"), BankName.HDFC, "payout"));
        assertThat(plan.lines()).containsExactlyInAnyOrder(
                new PostingLine(payable.getId(), EntryType.DEBIT, new BigDecimal("500.00")),
                new PostingLine(hdfc.getId(), EntryType.CREDIT, new BigDecimal("500.00"))
        );
    }

    @Test
    void factory_selects_strategy_by_transaction_type() {
        CaptureStrategy capture = new CaptureStrategy(accounts);
        RefundStrategy refund = new RefundStrategy(accounts);
        PayoutStrategy payout = new PayoutStrategy(accounts);
        PostingStrategyFactory factory = new PostingStrategyFactory(List.of(capture, refund, payout));
        assertThat(factory.forType(TransactionType.CAPTURE)).isSameAs(capture);
        assertThat(factory.forType(TransactionType.REFUND)).isSameAs(refund);
        assertThat(factory.forType(TransactionType.PAYOUT)).isSameAs(payout);
        assertThatThrownBy(() -> factory.forType(TransactionType.REVERSAL)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refundRejectsFeeMismatchAndExtraPrecisionBeforeResolvingAccounts() {
        var strategy = new RefundStrategy(accounts);
        var merchant = UUID.randomUUID();
        var nine = new BigDecimal("9");
        var extra = new BigDecimal("9.001");
        for (var ctx : List.of(
                new PostingContext(merchant, Currency.INR, BigDecimal.TEN, BigDecimal.ONE, nine, null, null),
                new PostingContext(merchant, Currency.INR, BigDecimal.TEN, BigDecimal.ZERO, nine, null, null),
                new PostingContext(merchant, Currency.INR, extra, BigDecimal.ZERO, extra, null, null))) {
            assertThatThrownBy(() -> strategy.plan(ctx)).isInstanceOf(LedgerException.class);
        }
        verifyNoInteractions(accounts);
    }
}
