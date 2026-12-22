package com.paylite.ledger.service;

import com.paylite.ledger.config.Money;
import com.paylite.ledger.dto.Requests.ReverseRequest;
import com.paylite.ledger.dto.Responses.EntryResponse;
import com.paylite.ledger.dto.Responses.LedgerResponse;
import com.paylite.ledger.entity.Account;
import com.paylite.ledger.entity.JournalEntry;
import com.paylite.ledger.entity.JournalTransaction;
import com.paylite.ledger.entity.PostingReference;
import com.paylite.ledger.enums.AccountStatus;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.EntryType;
import com.paylite.ledger.enums.TransactionType;
import com.paylite.ledger.exception.*;
import com.paylite.ledger.repository.AccountRepository;
import com.paylite.ledger.repository.JournalEntryRepository;
import com.paylite.ledger.repository.JournalTransactionRepository;
import com.paylite.ledger.repository.PostingReferenceRepository;
import com.paylite.ledger.strategy.PostingStrategyFactory;
import com.paylite.ledger.strategy.PostingTypes.PostingContext;
import com.paylite.ledger.strategy.PostingTypes.PostingLine;
import com.paylite.ledger.strategy.PostingTypes.PostingPlan;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class LedgerPostingExecutor {
    private final PostingStrategyFactory factory;
    private final AccountRepository accountRepo;
    private final JournalTransactionRepository txRepo;
    private final JournalEntryRepository entryRepo;
    private final PostingReferenceRepository refRepo;
    private final BalanceService balances;

    private static BigDecimal sum(PostingPlan p, EntryType t) {
        return p.lines().stream().filter(l -> l.type() == t).map(PostingLine::amount).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // Only this signal commits a new rejection. All other posting failures roll back.
    private static final class RejectedRefund extends InsufficientBalanceException {
        private RejectedRefund() {
            super("Merchant balance would go negative");
        }
    }

    @Transactional(noRollbackFor = RejectedRefund.class)
    public LedgerResponse post(TransactionType t, String ref, PostingContext c) {
        String fingerprint = RequestFingerprint.posting(t, c);
        Optional<PostingReference> replay = refRepo.findByReferenceId(ref);
        if (replay.isPresent()) return replayIfEquivalent(replay.get(), fingerprint);
        log.debug("event=posting_plan type={}", t);
        PostingPlan plan = factory.forType(t).plan(c);
        return execute(t, ref, plan, null, fingerprint);
    }

    @Transactional(readOnly = true)
    public LedgerResponse replayPost(TransactionType t, String ref, PostingContext c) {
        PostingReference existing = refRepo.findByReferenceId(ref).orElseThrow();
        return replayIfEquivalent(existing, RequestFingerprint.posting(t, c));
    }

    @Transactional
    public LedgerResponse reverse(String ref, UUID id, ReverseRequest r) {
        String fingerprint = RequestFingerprint.reversal(id, r);
        Optional<PostingReference> replay = refRepo.findByReferenceId(ref);
        if (replay.isPresent()) return replayIfEquivalent(replay.get(), fingerprint);
        JournalTransaction original = txRepo.findById(id).orElseThrow(() -> new TransactionNotFoundException(id));
        if (original.getTransactionType() == TransactionType.REVERSAL || txRepo.existsByReversalOfId(id)) {
            throw new AlreadyReversedException(id);
        }
        List<PostingLine> lines = entryRepo.findByTransaction_Id(id).stream()
            .map(e -> new PostingLine(e.getAccount().getId(), e.getEntryType() == EntryType.DEBIT ? EntryType.CREDIT : EntryType.DEBIT, e.getAmount()))
            .toList();
        return execute(TransactionType.REVERSAL, ref,
            new PostingPlan(original.getCurrency(), "Reversal of " + id + ": " + r.reason(), lines), id, fingerprint);
    }

    @Transactional(readOnly = true)
    public LedgerResponse replayReverse(String ref, UUID id, ReverseRequest r) {
        PostingReference existing = refRepo.findByReferenceId(ref).orElseThrow();
        return replayIfEquivalent(existing, RequestFingerprint.reversal(id, r));
    }

    private LedgerResponse execute(TransactionType type, String ref, PostingPlan p, UUID reversal, String fingerprint) {
        BigDecimal debit = sum(p, EntryType.DEBIT), credit = sum(p, EntryType.CREDIT);
        if (p.lines().size() < 2 || debit.compareTo(credit) != 0 || debit.signum() <= 0) {
            throw new UnbalancedTransactionException(debit, credit);
        }
        Set<UUID> ids = p.lines().stream().map(PostingLine::accountId).collect(Collectors.toSet());
        Map<UUID, Account> locked = accountRepo.lockAllByIdIn(ids).stream().collect(Collectors.toMap(Account::getId, a -> a));
        log.debug("event=accounts_locked type={} count={}", type, locked.size());
        if (locked.size() != ids.size()) {
            throw new AccountNotFoundException("An account in this posting does not exist");
        }
        Optional<PostingReference> replay = refRepo.findByReferenceId(ref);
        if (replay.isPresent()) {
            return replayIfEquivalent(replay.get(), fingerprint);
        }
        if (reversal != null && txRepo.existsByReversalOfId(reversal)) {
            throw new AlreadyReversedException(reversal);
        }
        Map<UUID, BigDecimal> delta = new HashMap<>();
        for (PostingLine l : p.lines()) {
            Account a = locked.get(l.accountId());
            if (a.getCurrency() != p.currency()) {
                throw new CurrencyMismatchException("Account " + a.getId() + " is " + a.getCurrency());
            }
            if (a.getStatus() != AccountStatus.ACTIVE) {
                throw new LedgerException(HttpStatus.CONFLICT, "ACCOUNT_FROZEN", "Account is frozen");
            }
            if (l.amount() == null || l.amount().signum() <= 0) {
                throw new UnbalancedTransactionException(debit, credit);
            }
            BigDecimal signed = l.type().name().equals(a.getNormalBalance().name()) ? l.amount() : l.amount().negate();
            delta.merge(a.getId(), signed, BigDecimal::add);
        }
        for (var e : delta.entrySet()) {
            Account a = locked.get(e.getKey());
            if (a.getAccountType() == AccountType.MERCHANT_PAYABLE && balances.compute(a).add(e.getValue()).signum() < 0) {
                if (type == TransactionType.REFUND) {
                    refRepo.saveAndFlush(PostingReference.rejectedRefund(ref, fingerprint));
                    afterCommit(() -> log.info("event=refund_rejection_saved code=INSUFFICIENT_BALANCE"));
                    throw new RejectedRefund();
                }
                throw new InsufficientBalanceException("Merchant balance would go negative");
            }
        }
        JournalTransaction tx = txRepo.save(new JournalTransaction(type, ref, p.description(), p.currency(), Money.of(debit), Money.of(credit), reversal));
        List<JournalEntry> saved = entryRepo.saveAll(p.lines().stream().map(l -> new JournalEntry(tx, locked.get(l.accountId()), l.type(), Money.of(l.amount()))).toList());
        refRepo.saveAndFlush(new PostingReference(ref, tx.getId(), type.name(), fingerprint));
        UUID txId = tx.getId();
        int entryCount = saved.size();
        afterCommit(() -> log.info("event=posting_committed type={} txId={} entries={}", type, txId, entryCount));
        return toResponse(tx, saved, false);
    }

    // A flush can still roll back. Only a real Spring commit can announce a new posting.
    private static void afterCommit(Runnable event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()) {
            log.debug("event=commit_log_skipped reason=no_transaction_synchronization");
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                event.run();
            }
        });
    }

    private LedgerResponse toResponse(JournalTransaction t, boolean replay) {
        return toResponse(t, entryRepo.findByTransaction_Id(t.getId()), replay);
    }

    private LedgerResponse replayIfEquivalent(PostingReference ref, String fingerprint) {
        if (ref.getRequestFingerprint() == null) {
            // The original gross and retained fee of a legacy refund cannot be recovered from net journal entries.
            // Do not silently accept an unverifiable replay or post a second transaction.
            throw new LedgerException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                "Legacy posting reference cannot be verified; reconcile the original transaction before any retry");
        }
        if (!ref.getRequestFingerprint().equals(fingerprint)) {
            throw LedgerException.idempotencyKeyReused();
        }
        if ("INSUFFICIENT_BALANCE".equals(ref.getFailureCode())) {
            log.info("event=refund_rejection_replayed code=INSUFFICIENT_BALANCE");
            throw new InsufficientBalanceException("Merchant balance would go negative");
        }
        JournalTransaction previous = txRepo.findById(ref.getTransactionId()).orElseThrow();
        LedgerResponse result = toResponse(previous, true);
        log.info("event=posting_replayed type={} txId={}", previous.getTransactionType(), previous.getId());
        return result;
    }

    private LedgerResponse toResponse(JournalTransaction t, List<JournalEntry> es, boolean replay) {
        return new LedgerResponse(
            t.getId(),
            t.getReferenceId(),
            t.getTransactionType(),
            t.getCurrency(),
            Money.of(t.getTotalDebit()),
            Money.of(t.getTotalCredit()),
            t.getCreatedAt(),
            es.stream().map(e -> new EntryResponse(e.getAccount().getId(), e.getAccount().getAccountName(), e.getEntryType(), Money.of(e.getAmount()))).toList(),
            replay
        );
    }
}
