package com.paylite.ledger.service;

import com.paylite.ledger.config.Money;
import com.paylite.ledger.dto.Requests.CaptureRequest;
import com.paylite.ledger.dto.Requests.PayoutRequest;
import com.paylite.ledger.dto.Requests.RefundRequest;
import com.paylite.ledger.dto.Requests.ReverseRequest;
import com.paylite.ledger.dto.Responses.LedgerResponse;
import com.paylite.ledger.enums.TransactionType;
import com.paylite.ledger.exception.AlreadyReversedException;
import com.paylite.ledger.exception.LedgerException;
import com.paylite.ledger.exception.UnbalancedTransactionException;
import com.paylite.ledger.repository.JournalTransactionRepository;
import com.paylite.ledger.repository.PostingReferenceRepository;
import com.paylite.ledger.strategy.PostingTypes.PostingContext;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.UUID;
import java.util.function.Supplier;

@Service
@RequiredArgsConstructor
public class LedgerService {
    private final LedgerPostingExecutor executor;
    private final AccountService accounts;
    private final PostingReferenceRepository refRepo;
    private final JournalTransactionRepository txRepo;
//Validates and records payment capture
    public LedgerResponse capture(String ref, CaptureRequest r) {
        BigDecimal amount = exactMoney(r.amount(), false), fee = exactMoney(r.fee(), true), net = exactMoney(r.net(), false);
        BigDecimal expectedCredit = net.add(fee);
        if (amount.compareTo(expectedCredit) != 0 || amount.signum() <= 0) {
            throw new UnbalancedTransactionException(amount, expectedCredit);
        }
        PostingContext ctx = new PostingContext(r.merchantId(), r.currency(), amount, fee, net, null, r.description());
        // Check known references before provisioning an account. Provision outside the posting
        // transaction to avoid exhausting the connection pool with nested REQUIRES_NEW calls.
        if (refRepo.findByReferenceId(ref).isPresent()) {
            return executor.replayPost(TransactionType.CAPTURE, ref, ctx);
        }
        accounts.createMerchantAccount(r.merchantId(), r.currency());
        return executeWithRaceGuard(() -> executor.post(TransactionType.CAPTURE, ref, ctx), ref, () -> executor.replayPost(TransactionType.CAPTURE, ref, ctx));
    }
//Validates and records refund
    public LedgerResponse refund(String ref, RefundRequest r) {
        BigDecimal amount = exactMoney(r.amount(), false), fee = exactMoney(r.fee(), true), net = exactMoney(r.net(), false);
        if (fee.signum() != 0) {
            throw new LedgerException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Refund fee must be zero");
        }
        if (amount.compareTo(net) != 0) {
            throw new UnbalancedTransactionException(net, amount);
        }
        PostingContext ctx = new PostingContext(r.merchantId(), r.currency(), amount, fee, net, null, r.description());
        return executeWithRaceGuard(() -> executor.post(TransactionType.REFUND, ref, ctx), ref, () -> executor.replayPost(TransactionType.REFUND, ref, ctx));
    }
//	Processes simulated merchant payout
    public LedgerResponse payout(String ref, PayoutRequest r) {
        BigDecimal a = exactMoney(r.amount(), false);
        PostingContext ctx = new PostingContext(r.merchantId(), r.currency(), a, Money.ZERO, a, r.bank(), r.description());
        return executeWithRaceGuard(() -> executor.post(TransactionType.PAYOUT, ref, ctx), ref, () -> executor.replayPost(TransactionType.PAYOUT, ref, ctx));
    }
//Reverses an existing transaction
    public LedgerResponse reverse(String ref, UUID id, ReverseRequest r) {
        try {
            return executeWithRaceGuard(() -> executor.reverse(ref, id, r), ref, () -> executor.replayReverse(ref, id, r));
        } catch (DataIntegrityViolationException e) {
            if (txRepo.existsByReversalOfId(id)) {
                throw new AlreadyReversedException(id);
            }
            throw e;
        }
    }
//Validates monetary amounts
    // Validate money before constructing a fingerprint; never silently round input.
    private static BigDecimal exactMoney(BigDecimal value, boolean allowZero) {
        try {
            if (value == null) throw new ArithmeticException();
            BigDecimal amount = value.setScale(2, RoundingMode.UNNECESSARY);
            if (amount.precision() - amount.scale() > 15
                    || amount.signum() < 0 || (!allowZero && amount.signum() == 0)) {
                throw new ArithmeticException();
            }
            return amount;
        } catch (ArithmeticException e) {
            throw new LedgerException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED",
                    "Invalid decimal monetary amount");
        }
    }
//	Handles concurrent posting conflicts
    private LedgerResponse executeWithRaceGuard(Supplier<LedgerResponse> action, String ref, Supplier<LedgerResponse> replayAction) {
        try {
            return action.get();
        } catch (DataIntegrityViolationException e) {
            if (refRepo.findByReferenceId(ref).isPresent()) {
                return replayAction.get();
            }
            throw e;
        }
    }
}
