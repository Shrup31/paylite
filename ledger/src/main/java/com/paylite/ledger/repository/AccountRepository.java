package com.paylite.ledger.repository;

import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.Currency;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AccountRepository extends JpaRepository<Account, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id in :ids order by a.id")
    List<Account> lockAllByIdIn(@Param("ids") Collection<UUID> ids);

    Optional<Account> findByMerchantIdAndCurrencyAndAccountType(UUID m, Currency c, AccountType t);

    Optional<Account> findByAccountTypeAndAccountNameAndCurrency(AccountType t, String n, Currency c);

    Optional<Account> findFirstByAccountTypeAndCurrency(AccountType t, Currency c);

    long countByMerchantId(UUID merchantId);

    Page<Account> findByMerchantId(UUID m, Pageable p);
}
