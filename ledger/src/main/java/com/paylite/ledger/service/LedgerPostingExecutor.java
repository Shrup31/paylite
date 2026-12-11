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

    @Transactional
    public LedgerResponse post(TransactionType t, String ref, PostingContext c) {
        PostingPlan plan = factory.forType(t).plan(c);
        Optional<PostingReference> replay = refRepo.findByReferenceId(ref);
        if (replay.isPresent()) {
            return replayIfEquivalent(replay.get(), t, plan, null);
        }
        return execute(t, ref, plan, null);
    }

    @Transactional(readOnly = true)
    public LedgerResponse replayPost(TransactionType t, String ref, PostingContext c) {
        PostingPlan plan = factory.forType(t).plan(c);
        PostingReference existing = refRepo.findByReferenceId(ref).orElseThrow();
        return replayIfEquivalent(existing, t, plan, null);
    }

    @Transactional
    public LedgerResponse reverse(String ref, UUID id, ReverseRequest r) {
        Optional<PostingReference> replay = refRepo.findByReferenceId(ref);
        if (replay.isPresent()) {
            return replayReverseInternal(replay.get(), id, r);
        }
        JournalTransaction original = txRepo.findById(id).orElseThrow(() -> new TransactionNotFoundException(id));
        if (original.getTransactionType() == TransactionType.REVERSAL || txRepo.existsByReversalOfId(id)) {
            throw new AlreadyReversedException(id);
        }
        List<PostingLine> lines = entryRepo.findByTransaction_Id(id).stream()
                .map(e -> new PostingLine(e.getAccount().getId(), e.getEntryType() == EntryType.DEBIT ? EntryType.CREDIT : EntryType.DEBIT, e.getAmount()))
                .toList();
        return execute(TransactionType.REVERSAL, ref, new PostingPlan(original.getCurrency(), "Reversal of " + id + ": " + r.reason(), lines), id);
    }

    @Transactional(readOnly = true)
    public LedgerResponse replayReverse(String ref, UUID id, ReverseRequest r) {
        PostingReference existing = refRepo.findByReferenceId(ref).orElseThrow();
        return replayReverseInternal(existing, id, r);
    }

    private LedgerResponse replayReverseInternal(PostingReference replay, UUID id, ReverseRequest r) {
        JournalTransaction previous = txRepo.findById(replay.getTransactionId()).orElseThrow();
        if (previous.getTransactionType() != TransactionType.REVERSAL || !id.equals(previous.getReversalOfId())) {
            throw LedgerException.idempotencyKeyReused();
        }
        if (!Objects.equals(previous.getDescription(), "Reversal of " + id + ": " + r.reason())) {
            throw LedgerException.idempotencyKeyReused();
        }
        return toResponse(previous, true);
    }

    private LedgerResponse execute(TransactionType type, String ref, PostingPlan p, UUID reversal) {
        BigDecimal debit = sum(p, EntryType.DEBIT), credit = sum(p, EntryType.CREDIT);
        if (p.lines().size() < 2 || debit.compareTo(credit) != 0 || debit.signum() <= 0) {
            throw new UnbalancedTransactionException(debit, credit);
        }
        Set<UUID> ids = p.lines().stream().map(PostingLine::accountId).collect(Collectors.toSet());
        Map<UUID, Account> locked = accountRepo.lockAllByIdIn(ids).stream().collect(Collectors.toMap(Account::getId, a -> a));
        if (locked.size() != ids.size()) {
            throw new AccountNotFoundException("An account in this posting does not exist");
        }
        Optional<PostingReference> replay = refRepo.findByReferenceId(ref);
        if (replay.isPresent()) {
            return replayIfEquivalent(replay.get(), type, p, reversal);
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
                throw new InsufficientBalanceException("Merchant balance would go negative");
            }
        }
        JournalTransaction tx = txRepo.save(new JournalTransaction(type, ref, p.description(), p.currency(), Money.of(debit), Money.of(credit), reversal));
        List<JournalEntry> saved = entryRepo.saveAll(p.lines().stream().map(l -> new JournalEntry(tx, locked.get(l.accountId()), l.type(), Money.of(l.amount()))).toList());
        refRepo.saveAndFlush(new PostingReference(ref, tx.getId(), type.name()));
        log.info("Posted {} ref={} tx={} amount={} {}", type, ref, tx.getId(), Money.of(debit), p.currency());
        return toResponse(tx, saved, false);
    }

    private LedgerResponse toResponse(JournalTransaction t, boolean replay) {
        return toResponse(t, entryRepo.findByTransaction_Id(t.getId()), replay);
    }

    private LedgerResponse replayIfEquivalent(PostingReference ref, TransactionType type, PostingPlan plan, UUID reversal) {
        JournalTransaction previous = txRepo.findById(ref.getTransactionId()).orElseThrow();
        if (previous.getTransactionType() != type || previous.getCurrency() != plan.currency()
                || !Objects.equals(previous.getDescription(), plan.description())
                || !Objects.equals(previous.getReversalOfId(), reversal)) {
            throw LedgerException.idempotencyKeyReused();
        }
        Map<String, BigDecimal> requested = plan.lines().stream().collect(Collectors.groupingBy(
                l -> l.accountId() + ":" + l.type(), Collectors.collectingAndThen(
                        Collectors.reducing(BigDecimal.ZERO, PostingLine::amount, BigDecimal::add), Money::of)));
        Map<String, BigDecimal> recorded = entryRepo.findByTransaction_Id(previous.getId()).stream().collect(Collectors.groupingBy(
                e -> e.getAccount().getId() + ":" + e.getEntryType(), Collectors.collectingAndThen(
                        Collectors.reducing(BigDecimal.ZERO, JournalEntry::getAmount, BigDecimal::add), Money::of)));
        if (!requested.equals(recorded)) {
            throw LedgerException.idempotencyKeyReused();
        }
        return toResponse(previous, true);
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
