package com.paylite.ledger.service;

import com.paylite.ledger.dto.Requests.ReverseRequest;
import com.paylite.ledger.entity.Account;
import com.paylite.ledger.entity.JournalEntry;
import com.paylite.ledger.entity.JournalTransaction;
import com.paylite.ledger.entity.PostingReference;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.EntryType;
import com.paylite.ledger.enums.NormalBalance;
import com.paylite.ledger.enums.TransactionType;
import com.paylite.ledger.exception.AlreadyReversedException;
import com.paylite.ledger.exception.CurrencyMismatchException;
import com.paylite.ledger.exception.InsufficientBalanceException;
import com.paylite.ledger.exception.LedgerException;
import com.paylite.ledger.exception.UnbalancedTransactionException;
import com.paylite.ledger.repository.AccountRepository;
import com.paylite.ledger.repository.JournalEntryRepository;
import com.paylite.ledger.repository.JournalTransactionRepository;
import com.paylite.ledger.repository.PostingReferenceRepository;
import com.paylite.ledger.strategy.PostingStrategy;
import com.paylite.ledger.strategy.PostingStrategyFactory;
import com.paylite.ledger.strategy.PostingTypes.PostingContext;
import com.paylite.ledger.strategy.PostingTypes.PostingLine;
import com.paylite.ledger.strategy.PostingTypes.PostingPlan;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LedgerPostingExecutorTest {
    @Mock
    PostingStrategyFactory factory;
    @Mock
    PostingStrategy strategy;
    @Mock
    AccountRepository accountRepo;
    @Mock
    JournalTransactionRepository txRepo;
    @Mock
    JournalEntryRepository entryRepo;
    @Mock
    PostingReferenceRepository refRepo;
    @Mock
    BalanceService balances;

    LedgerPostingExecutor executor;

    @BeforeEach
    void setUp() {
        executor = new LedgerPostingExecutor(factory, accountRepo, txRepo, entryRepo, refRepo, balances);
    }

    private static Account account(AccountType type, NormalBalance normal, Currency currency) {
        Account a = new Account(null, type.name(), type, normal, currency);
        ReflectionTestUtils.setField(a, "id", UUID.randomUUID());
        return a;
    }

    @Test
    void rejects_unbalanced_plan() {
        UUID a1 = UUID.randomUUID(), a2 = UUID.randomUUID();
        PostingContext ctx = new PostingContext(UUID.randomUUID(), Currency.INR, new BigDecimal("100.00"), BigDecimal.ZERO, new BigDecimal("90.00"), null, "unbalanced");
        when(factory.forType(TransactionType.CAPTURE)).thenReturn(strategy);
        when(strategy.plan(ctx)).thenReturn(new PostingPlan(Currency.INR, "unbalanced", List.of(
                new PostingLine(a1, EntryType.DEBIT, new BigDecimal("100.00")),
                new PostingLine(a2, EntryType.CREDIT, new BigDecimal("90.00"))
        )));

        assertThatThrownBy(() -> executor.post(TransactionType.CAPTURE, "ref-1", ctx))
                .isInstanceOf(UnbalancedTransactionException.class);
        verify(txRepo, never()).save(any());
    }

    @Test
    void rejects_negative_merchant_balance_on_refund() {
        Account merchant = account(AccountType.MERCHANT_PAYABLE, NormalBalance.CREDIT, Currency.INR);
        Account clearing = account(AccountType.CUSTOMER_CLEARING, NormalBalance.DEBIT, Currency.INR);
        PostingContext ctx = new PostingContext(UUID.randomUUID(), Currency.INR, new BigDecimal("200.00"), BigDecimal.ZERO, new BigDecimal("200.00"), null, "refund");
        when(factory.forType(TransactionType.REFUND)).thenReturn(strategy);
        when(strategy.plan(ctx)).thenReturn(new PostingPlan(Currency.INR, "refund", List.of(
                new PostingLine(merchant.getId(), EntryType.DEBIT, new BigDecimal("200.00")),
                new PostingLine(clearing.getId(), EntryType.CREDIT, new BigDecimal("200.00"))
        )));
        when(refRepo.findByReferenceId("ref-neg")).thenReturn(Optional.empty());
        when(accountRepo.lockAllByIdIn(Set.of(merchant.getId(), clearing.getId()))).thenReturn(List.of(merchant, clearing));
        when(balances.compute(merchant)).thenReturn(new BigDecimal("100.00"));

        assertThatThrownBy(() -> executor.post(TransactionType.REFUND, "ref-neg", ctx))
                .isInstanceOf(InsufficientBalanceException.class);
        verify(txRepo, never()).save(any());
    }

    @Test
    void rejects_currency_mismatch() {
        Account merchantUsd = account(AccountType.MERCHANT_PAYABLE, NormalBalance.CREDIT, Currency.USD);
        Account clearingInr = account(AccountType.CUSTOMER_CLEARING, NormalBalance.DEBIT, Currency.INR);
        PostingContext ctx = new PostingContext(UUID.randomUUID(), Currency.INR, new BigDecimal("100.00"), BigDecimal.ZERO, new BigDecimal("100.00"), null, "mismatch");
        when(factory.forType(TransactionType.CAPTURE)).thenReturn(strategy);
        when(strategy.plan(ctx)).thenReturn(new PostingPlan(Currency.INR, "mismatch", List.of(
                new PostingLine(clearingInr.getId(), EntryType.DEBIT, new BigDecimal("100.00")),
                new PostingLine(merchantUsd.getId(), EntryType.CREDIT, new BigDecimal("100.00"))
        )));
        when(refRepo.findByReferenceId("ref-cur")).thenReturn(Optional.empty());
        when(accountRepo.lockAllByIdIn(Set.of(clearingInr.getId(), merchantUsd.getId()))).thenReturn(List.of(clearingInr, merchantUsd));

        assertThatThrownBy(() -> executor.post(TransactionType.CAPTURE, "ref-cur", ctx))
                .isInstanceOf(CurrencyMismatchException.class);
    }

    @Test
    void rejects_double_reversal() {
        UUID txId = UUID.randomUUID();
        JournalTransaction orig = new JournalTransaction(TransactionType.CAPTURE, "orig", "d", Currency.INR, new BigDecimal("100.00"), new BigDecimal("100.00"), null);
        ReflectionTestUtils.setField(orig, "id", txId);
        when(refRepo.findByReferenceId("rev-2")).thenReturn(Optional.empty());
        when(txRepo.findById(txId)).thenReturn(Optional.of(orig));
        when(txRepo.existsByReversalOfId(txId)).thenReturn(true);

        assertThatThrownBy(() -> executor.reverse("rev-2", txId, new ReverseRequest("duplicate")))
                .isInstanceOf(AlreadyReversedException.class);
    }

    @Test
    void rejects_idempotency_key_reuse_for_different_amount() {
        Account merchant = account(AccountType.MERCHANT_PAYABLE, NormalBalance.CREDIT, Currency.INR);
        Account clearing = account(AccountType.CUSTOMER_CLEARING, NormalBalance.DEBIT, Currency.INR);
        UUID prevTxId = UUID.randomUUID();
        JournalTransaction prevTx = new JournalTransaction(TransactionType.CAPTURE, "ref-dup", "desc", Currency.INR, new BigDecimal("100.00"), new BigDecimal("100.00"), null);
        ReflectionTestUtils.setField(prevTx, "id", prevTxId);
        PostingReference existingRef = new PostingReference("ref-dup", prevTxId, "CAPTURE");
        PostingContext newCtx = new PostingContext(UUID.randomUUID(), Currency.INR, new BigDecimal("200.00"), BigDecimal.ZERO, new BigDecimal("200.00"), null, "desc");

        when(factory.forType(TransactionType.CAPTURE)).thenReturn(strategy);
        when(strategy.plan(newCtx)).thenReturn(new PostingPlan(Currency.INR, "desc", List.of(
                new PostingLine(clearing.getId(), EntryType.DEBIT, new BigDecimal("200.00")),
                new PostingLine(merchant.getId(), EntryType.CREDIT, new BigDecimal("200.00"))
        )));
        when(refRepo.findByReferenceId("ref-dup")).thenReturn(Optional.of(existingRef));
        when(txRepo.findById(prevTxId)).thenReturn(Optional.of(prevTx));
        when(entryRepo.findByTransaction_Id(prevTxId)).thenReturn(List.of(
                new JournalEntry(prevTx, clearing, EntryType.DEBIT, new BigDecimal("100.00")),
                new JournalEntry(prevTx, merchant, EntryType.CREDIT, new BigDecimal("100.00"))
        ));

        assertThatThrownBy(() -> executor.post(TransactionType.CAPTURE, "ref-dup", newCtx))
                .isInstanceOf(LedgerException.class)
                .satisfies(ex -> assertThat(((LedgerException) ex).getCode()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
    }
}
