package com.paylite.ledger.repository;

import com.paylite.ledger.entity.JournalEntry;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.EntryType;
import com.paylite.ledger.enums.TransactionType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface JournalEntryRepository extends JpaRepository<JournalEntry, UUID> {
    @Query("select coalesce(sum(e.amount),0) from JournalEntry e where e.account.id=:id and e.entryType=:type")
    BigDecimal sumByAccountAndType(@Param("id") UUID id, @Param("type") EntryType type);

    @Query("select coalesce(sum(e.amount),0) from JournalEntry e where e.entryType=:type and e.currency=:currency")
    BigDecimal sumAllByTypeAndCurrency(@Param("type") EntryType type, @Param("currency") Currency currency);

    long countByAccount_IdAndCreatedAtGreaterThanEqualAndCreatedAtLessThan(UUID id, Instant from, Instant to);

    List<JournalEntry> findByTransaction_Id(UUID id);

    @Query("select e from JournalEntry e where e.account.id=:id and e.createdAt>=:from and e.createdAt<:to")
    Page<JournalEntry> findStatement(@Param("id") UUID id, @Param("from") Instant from, @Param("to") Instant to, Pageable pageable);

    @Query("select coalesce(sum(e.amount),0) from JournalEntry e where e.account.accountType=:accType and e.entryType=:entryType and e.transaction.transactionType=:txType and e.currency=:currency and e.createdAt>=:from and e.createdAt<:to and exists (select 1 from JournalEntry m where m.transaction=e.transaction and m.account.id=:merchantAccountId)")
    BigDecimal sumForMerchantTransactions(@Param("merchantAccountId") UUID m, @Param("accType") AccountType a, @Param("entryType") EntryType e, @Param("txType") TransactionType t, @Param("currency") Currency c, @Param("from") Instant f, @Param("to") Instant to);

    @Query("select coalesce(sum(e.amount),0) from JournalEntry e where e.account.id=:id and e.entryType=:type and e.createdAt>=:from and e.createdAt<:to")
    BigDecimal sumForAccountInRange(@Param("id") UUID id, @Param("type") EntryType t, @Param("from") Instant f, @Param("to") Instant to);
}
