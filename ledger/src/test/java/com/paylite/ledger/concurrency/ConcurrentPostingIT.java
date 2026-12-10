package com.paylite.ledger.concurrency;

import com.paylite.ledger.LedgerApplication;
import com.paylite.ledger.TestSecurityConfig;
import com.paylite.ledger.dto.Requests.CaptureRequest;
import com.paylite.ledger.dto.Requests.RefundRequest;
import com.paylite.ledger.dto.Responses.TrialBalanceLine;
import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.exception.InsufficientBalanceException;
import com.paylite.ledger.service.AccountService;
import com.paylite.ledger.service.BalanceService;
import com.paylite.ledger.service.LedgerService;
import com.paylite.ledger.service.ReportService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = LedgerApplication.class, properties = "spring.datasource.url=jdbc:h2:mem:ledgerconcurrency;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DEFAULT_NULL_ORDERING=HIGH;LOCK_TIMEOUT=20000;INIT=CREATE SCHEMA IF NOT EXISTS ledger")
@ActiveProfiles("test")
@Import(TestSecurityConfig.class)
class ConcurrentPostingIT {
    @Autowired
    LedgerService ledger;
    @Autowired
    AccountService accounts;
    @Autowired
    BalanceService balances;
    @Autowired
    ReportService reports;

    @Test
    void fifty_parallel_captures_remain_balanced() throws Exception {
        UUID merchant = UUID.randomUUID();
        Account account = accounts.createMerchantAccount(merchant, Currency.INR);
        ExecutorService pool = Executors.newFixedThreadPool(20);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 50; i++) {
                String ref = "parallel-" + merchant + "-" + i;
                futures.add(pool.submit(() -> ledger.capture(ref, new CaptureRequest(merchant, Currency.INR, new BigDecimal("100.00"), new BigDecimal("2.00"), new BigDecimal("98.00"), "parallel"))));
            }
            for (Future<?> f : futures) f.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(balances.compute(account)).isEqualByComparingTo("4900.00");
        assertThat(reports.trialBalance()).allMatch(TrialBalanceLine::balanced);
    }

    @Test
    void concurrent_refunds_cannot_overdraw() throws Exception {
        UUID merchant = UUID.randomUUID();
        Account account = accounts.createMerchantAccount(merchant, Currency.INR);
        ledger.capture("seed-" + merchant, new CaptureRequest(merchant, Currency.INR, new BigDecimal("500.00"), BigDecimal.ZERO, new BigDecimal("500.00"), "seed"));
        ExecutorService pool = Executors.newFixedThreadPool(5);
        List<Future<Boolean>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 5; i++) {
                String ref = "refund-" + merchant + "-" + i;
                futures.add(pool.submit(() -> {
                    try {
                        ledger.refund(ref, new RefundRequest(merchant, Currency.INR, new BigDecimal("200.00"), BigDecimal.ZERO, new BigDecimal("200.00"), "parallel refund"));
                        return true;
                    } catch (InsufficientBalanceException e) {
                        return false;
                    }
                }));
            }
            int successes = 0;
            for (Future<Boolean> f : futures) if (f.get(60, TimeUnit.SECONDS)) successes++;
            assertThat(successes).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
        assertThat(balances.compute(account)).isEqualByComparingTo("100.00");
    }
}
