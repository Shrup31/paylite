package com.paylite.ledger.concurrency;

import com.paylite.ledger.LedgerApplication;
import com.paylite.ledger.TestSecurityConfig;
import com.paylite.ledger.dto.Requests.BankName;
import com.paylite.ledger.dto.Requests.CaptureRequest;
import com.paylite.ledger.dto.Requests.PayoutRequest;
import com.paylite.ledger.dto.Requests.RefundRequest;
import com.paylite.ledger.dto.Requests.ReverseRequest;
import com.paylite.ledger.dto.Responses.LedgerResponse;
import com.paylite.ledger.dto.Responses.TrialBalanceLine;
import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.exception.AlreadyReversedException;
import com.paylite.ledger.exception.InsufficientBalanceException;
import com.paylite.ledger.repository.AccountRepository;
import com.paylite.ledger.repository.JournalTransactionRepository;
import com.paylite.ledger.repository.PostingReferenceRepository;
import com.paylite.ledger.security.CurrentUser;
import com.paylite.ledger.service.AccountService;
import com.paylite.ledger.service.BalanceService;
import com.paylite.ledger.service.LedgerService;
import com.paylite.ledger.service.ReportService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(classes = LedgerApplication.class, properties = "spring.datasource.url=jdbc:h2:mem:ledgerconcurrency;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DEFAULT_NULL_ORDERING=HIGH;LOCK_TIMEOUT=20000;INIT=CREATE SCHEMA IF NOT EXISTS ledger")
@ActiveProfiles("test")
@Import(TestSecurityConfig.class)
class ConcurrentPostingIT {
    @Autowired
    LedgerService ledger;
    @Autowired
    AccountService accounts;
    @Autowired
    AccountRepository accountRepo;
    @Autowired
    JournalTransactionRepository txRepo;
    @Autowired
    BalanceService balances;
    @Autowired
    ReportService reports;

    private Map<Currency, TrialBalanceLine> trialByCurrency() {
        return reports.trialBalance().stream().collect(Collectors.toMap(TrialBalanceLine::currency, l -> l));
    }

    @Test
    void fifty_parallel_captures_for_new_merchant_succeed_and_balance_trial_balance() throws Exception {
        UUID merchant = UUID.randomUUID();
        assertThat(accountRepo.findByMerchantIdAndCurrencyAndAccountType(merchant, Currency.INR, AccountType.MERCHANT_PAYABLE)).isEmpty();

        Map<Currency, TrialBalanceLine> before = trialByCurrency();
        ExecutorService pool = Executors.newFixedThreadPool(50);
        CountDownLatch ready = new CountDownLatch(50);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<LedgerResponse>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 50; i++) {
                String ref = "parallel-new-" + merchant + "-" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    return ledger.capture(ref, new CaptureRequest(merchant, Currency.INR, new BigDecimal("100.00"), new BigDecimal("2.00"), new BigDecimal("98.00"), "parallel"));
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<LedgerResponse> responses = new ArrayList<>();
            for (Future<LedgerResponse> f : futures) {
                responses.add(f.get(60, TimeUnit.SECONDS));
            }
            assertThat(responses).hasSize(50);
            assertThat(responses).allMatch(r -> !r.idempotentReplay());
            Set<UUID> txIds = responses.stream().map(LedgerResponse::transactionId).collect(Collectors.toSet());
            assertThat(txIds).hasSize(50);
            assertThat(txRepo.findAllById(txIds)).hasSize(50);
        } finally {
            pool.shutdownNow();
        }

        List<Account> merchantAccounts = accountRepo.findAll().stream()
                .filter(a -> merchant.equals(a.getMerchantId()) && a.getCurrency() == Currency.INR)
                .toList();
        assertThat(merchantAccounts).hasSize(1);
        assertThat(balances.compute(merchantAccounts.getFirst())).isEqualByComparingTo("4900.00");

        Map<Currency, TrialBalanceLine> after = trialByCurrency();
        TrialBalanceLine inrBefore = before.get(Currency.INR);
        TrialBalanceLine inrAfter = after.get(Currency.INR);
        assertThat(inrAfter.balanced()).isTrue();
        assertThat(inrAfter.totalDebits().subtract(inrBefore.totalDebits())).isEqualByComparingTo("5000.00");
        assertThat(inrAfter.totalCredits().subtract(inrBefore.totalCredits())).isEqualByComparingTo("5000.00");

        TrialBalanceLine usdBefore = before.get(Currency.USD);
        TrialBalanceLine usdAfter = after.get(Currency.USD);
        assertThat(usdAfter.balanced()).isTrue();
        assertThat(usdAfter.totalDebits()).isEqualByComparingTo(usdBefore.totalDebits());
        assertThat(usdAfter.totalCredits()).isEqualByComparingTo(usdBefore.totalCredits());
    }

    @Test
    void concurrent_identical_captures_for_new_merchant_resolve_to_one_transaction() throws Exception {
        UUID merchant = UUID.randomUUID();
        assertThat(accountRepo.findByMerchantIdAndCurrencyAndAccountType(merchant, Currency.INR, AccountType.MERCHANT_PAYABLE)).isEmpty();
        String sharedRef = "same-ref-new-" + merchant;
        CaptureRequest req = new CaptureRequest(merchant, Currency.INR, new BigDecimal("1000.00"), new BigDecimal("20.00"), new BigDecimal("980.00"), "concurrent replay");

        int threads = 30;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<LedgerResponse>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    return ledger.capture(sharedRef, req);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<LedgerResponse> responses = new ArrayList<>();
            for (Future<LedgerResponse> f : futures) {
                responses.add(f.get(60, TimeUnit.SECONDS));
            }
            Set<UUID> txIds = responses.stream().map(LedgerResponse::transactionId).collect(Collectors.toSet());
            assertThat(txIds).hasSize(1);
            long freshCount = responses.stream().filter(r -> !r.idempotentReplay()).count();
            long replayCount = responses.stream().filter(LedgerResponse::idempotentReplay).count();
            assertThat(freshCount).isEqualTo(1);
            assertThat(replayCount).isEqualTo(threads - 1);
        } finally {
            pool.shutdownNow();
        }

        List<Account> merchantAccounts = accountRepo.findAll().stream()
                .filter(a -> merchant.equals(a.getMerchantId()) && a.getCurrency() == Currency.INR)
                .toList();
        assertThat(merchantAccounts).hasSize(1);
        assertThat(balances.compute(merchantAccounts.getFirst())).isEqualByComparingTo("980.00");
        assertThat(reports.trialBalance()).allMatch(TrialBalanceLine::balanced);
    }

    @Test
    void concurrent_refunds_cannot_overdraw() throws Exception {
        UUID merchant = UUID.randomUUID();
        ledger.capture("seed-" + merchant, new CaptureRequest(merchant, Currency.INR, new BigDecimal("500.00"), BigDecimal.ZERO, new BigDecimal("500.00"), "seed"));
        Account account = accounts.merchantAccount(merchant, Currency.INR);

        ExecutorService pool = Executors.newFixedThreadPool(5);
        CountDownLatch ready = new CountDownLatch(5);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 5; i++) {
                String ref = "refund-" + merchant + "-" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        ledger.refund(ref, new RefundRequest(merchant, Currency.INR, new BigDecimal("200.00"), BigDecimal.ZERO, new BigDecimal("200.00"), "parallel refund"));
                        return true;
                    } catch (InsufficientBalanceException e) {
                        return false;
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            int successes = 0;
            for (Future<Boolean> f : futures) {
                if (f.get(60, TimeUnit.SECONDS)) successes++;
            }
            assertThat(successes).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
        assertThat(balances.compute(account)).isEqualByComparingTo("100.00");
    }

    @Test
    void concurrent_payouts_cannot_overdraw() throws Exception {
        UUID merchant = UUID.randomUUID();
        ledger.capture("seed-payout-" + merchant, new CaptureRequest(merchant, Currency.INR, new BigDecimal("500.00"), BigDecimal.ZERO, new BigDecimal("500.00"), "seed"));
        Account account = accounts.merchantAccount(merchant, Currency.INR);

        ExecutorService pool = Executors.newFixedThreadPool(5);
        CountDownLatch ready = new CountDownLatch(5);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 5; i++) {
                String ref = "payout-" + merchant + "-" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        ledger.payout(ref, new PayoutRequest(merchant, Currency.INR, new BigDecimal("200.00"), BankName.HDFC, "parallel payout"));
                        return true;
                    } catch (InsufficientBalanceException e) {
                        return false;
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            int successes = 0;
            for (Future<Boolean> f : futures) {
                if (f.get(60, TimeUnit.SECONDS)) successes++;
            }
            assertThat(successes).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
        assertThat(balances.compute(account)).isEqualByComparingTo("100.00");
    }

    @Test
    void concurrent_reversals_with_distinct_keys_allow_only_one() throws Exception {
        UUID merchant = UUID.randomUUID();
        LedgerResponse cap = ledger.capture("cap-rev-" + merchant, new CaptureRequest(merchant, Currency.INR, new BigDecimal("100.00"), new BigDecimal("2.00"), new BigDecimal("98.00"), "to reverse"));
        Account account = accounts.merchantAccount(merchant, Currency.INR);

        ExecutorService pool = Executors.newFixedThreadPool(5);
        CountDownLatch ready = new CountDownLatch(5);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 5; i++) {
                String ref = "rev-" + merchant + "-" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        ledger.reverse(ref, cap.transactionId(), new ReverseRequest("concurrent reversal"));
                        return true;
                    } catch (AlreadyReversedException e) {
                        return false;
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            int successes = 0;
            for (Future<Boolean> f : futures) {
                if (f.get(60, TimeUnit.SECONDS)) successes++;
            }
            assertThat(successes).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(balances.compute(account)).isEqualByComparingTo("0.00");
    }

    @Autowired PostingReferenceRepository references;
    @Autowired TransactionTemplate transaction;

    @Test
    void duplicateRejectedRefundsPersistOneOutcome() throws Exception {
        UUID merchant = UUID.randomUUID();
        accounts.createMerchantAccount(merchant, Currency.INR);
        String key = "refund:" + UUID.randomUUID();
        long before = references.count(), postings = txRepo.count();
        var request = new RefundRequest(merchant, Currency.INR, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.TEN, null);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var start = new CountDownLatch(1);
            List<Future<?>> tasks = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                tasks.add(pool.submit(() -> {
                    start.await();
                    assertThrows(InsufficientBalanceException.class,
                            () -> ledger.refund(key, request));
                    return null;
                }));
            }
            start.countDown();
            for (var task : tasks) task.get(30, TimeUnit.SECONDS);
        }
        assertThat(txRepo.count()).isEqualTo(postings);
        assertThat(references.count()).isEqualTo(before + 1);
        assertThat(references.findByReferenceId(key).orElseThrow().getTransactionId()).isNull();
    }

    @Test
    void retryAfterRollbackAndLostAcknowledgementPostsOnlyOnce() {
        UUID merchant = UUID.randomUUID();
        ledger.capture("seed-" + merchant, new CaptureRequest(merchant, Currency.INR, BigDecimal.TEN,
                BigDecimal.ZERO, BigDecimal.TEN, null));
        var refund = new RefundRequest(merchant, Currency.INR, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE, null);
        String key = "refund:" + UUID.randomUUID();
        long before = txRepo.count();
        assertThrows(IllegalStateException.class, () ->
                transaction.executeWithoutResult(status -> {
                    ledger.refund(key, refund);
                    throw new IllegalStateException("interrupted before commit");
                }));
        assertThat(references.findByReferenceId(key)).isEmpty();
        assertThat(txRepo.count()).isEqualTo(before);
        ledger.refund(key, refund); // committed, but caller lost the response
        var replay = ledger.refund(key, refund);
        assertThat(replay.idempotentReplay()).isTrue();
        assertThat(replay.transactionId()).isEqualTo(references.findByReferenceId(key).orElseThrow().getTransactionId());
        assertThat(txRepo.count()).isEqualTo(before + 1);
    }

    @Test
    void readsUseConsistentSnapshotsDuringPosting() throws Exception {
        UUID merchant = UUID.randomUUID();
        var account = accounts.createMerchantAccount(merchant, Currency.INR);
        var user = new CurrentUser(UUID.randomUUID(), merchant, "MERCHANT_ADMIN", Set.of("LEDGER_READ"));
        var day = LocalDate.now(ZoneOffset.UTC);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var writer = pool.submit(() -> {
                for (int i = 0; i < 30; i++) {
                    ledger.capture("fund-" + merchant + i, new CaptureRequest(merchant, Currency.INR,
                            BigDecimal.TEN, BigDecimal.ONE, new BigDecimal("9"), null));
                    ledger.refund("return-" + merchant + i, new RefundRequest(merchant, Currency.INR,
                            new BigDecimal("9"), BigDecimal.ZERO, new BigDecimal("9"), null));
                }
            });
            do {
                assertThat(reports.trialBalance()).allMatch(TrialBalanceLine::balanced);
                var daily = reports.dailySummary(merchant, Currency.INR, day, user);
                assertThat(daily.net()).isEqualByComparingTo(daily.totalCaptured().subtract(daily.totalFees())
                        .subtract(daily.totalRefunds()));
                assertThat(balances.getBalance(account.getId(), user).balance().intValueExact()).isIn(0, 9);
            } while (!writer.isDone());
            writer.get();
        }
    }
}
