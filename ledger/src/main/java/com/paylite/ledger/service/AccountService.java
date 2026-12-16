package com.paylite.ledger.service;

import com.paylite.ledger.dto.Requests.BankName;
import com.paylite.ledger.dto.Responses.AccountResponse;
import com.paylite.ledger.dto.Responses.PageResponse;
import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.NormalBalance;
import com.paylite.ledger.exception.AccountNotFoundException;
import com.paylite.ledger.exception.LedgerException;
import com.paylite.ledger.repository.AccountRepository;
import com.paylite.ledger.security.CurrentUser;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class AccountService {
    private static final int LOCK_STRIPES = 256;
    private static final Set<String> ALLOWED_SORT_FIELDS = Set.of("createdAt", "accountName", "accountType", "normalBalance", "currency", "status", "id");

    private final AccountRepository accounts;
    private final TransactionTemplate requiresNew;
    private final Object[] creationLocks = new Object[LOCK_STRIPES];

    public AccountService(AccountRepository accounts, PlatformTransactionManager transactionManager) {
        this.accounts = accounts;
        TransactionTemplate tt = new TransactionTemplate(transactionManager);
        tt.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.requiresNew = tt;
        for (int i = 0; i < LOCK_STRIPES; i++) {
            creationLocks[i] = new Object();
        }
    }
//Creates or retrieves a merchant payable account
    public Account createMerchantAccount(UUID m, Currency c) {
        Optional<Account> existing = accounts.findByMerchantIdAndCurrencyAndAccountType(m, c, AccountType.MERCHANT_PAYABLE);
        if (existing.isPresent()) {
            return existing.get();
        }
        Object stripe = creationLocks[Math.floorMod(Objects.hash(m, c), LOCK_STRIPES)];
        synchronized (stripe) {
            try {
                return requiresNew.execute(status ->
                        accounts.findByMerchantIdAndCurrencyAndAccountType(m, c, AccountType.MERCHANT_PAYABLE)
                                .orElseGet(() -> accounts.saveAndFlush(
                                        new Account(m, "Merchant " + m + " payable", AccountType.MERCHANT_PAYABLE, NormalBalance.CREDIT, c))));
            } catch (DataIntegrityViolationException e) {
                return requiresNew.execute(status ->
                        accounts.findByMerchantIdAndCurrencyAndAccountType(m, c, AccountType.MERCHANT_PAYABLE)
                                .orElseThrow(() -> e));
            }
        }
    }
//Retrieves an existing merchant account
    public Account merchantAccount(UUID m, Currency c) {
        return accounts.findByMerchantIdAndCurrencyAndAccountType(m, c, AccountType.MERCHANT_PAYABLE).orElseThrow(() -> new AccountNotFoundException("No " + c + " account for merchant " + m));
    }
//	Retrieves clearing or fee income accounts
    public Account platformAccount(AccountType t, Currency c) {
        return accounts.findFirstByAccountTypeAndCurrency(t, c).orElseThrow(() -> new AccountNotFoundException("Platform account " + t + " " + c + " missing"));
    }
//	Retrieves a platform bank account
    public Account bankAccount(BankName b, Currency c) {
        return accounts.findByAccountTypeAndAccountNameAndCurrency(AccountType.PLATFORM_BANK, b + " bank", c).orElseThrow(() -> new AccountNotFoundException("Bank account " + b + " " + c + " missing"));
    }
//	Retrieves an account after ownership validation
    public Account getForUser(UUID id, CurrentUser u) {
        Account a = accounts.findById(id).orElseThrow(() -> new AccountNotFoundException("No account " + id));
        if (!u.isPlatformAdmin() && !u.ownsMerchant(a.getMerchantId()))
            throw new AccessDeniedException("Not your account");
        return a;
    }
//Returns authorized paginated accounts
    public PageResponse<AccountResponse> list(CurrentUser u, Pageable p) {
        p.getSort().forEach(order -> {
            if (!ALLOWED_SORT_FIELDS.contains(order.getProperty())) {
                throw new LedgerException(HttpStatus.BAD_REQUEST, "INVALID_SORT", "Invalid sort field");
            }
        });
        // JPA offsets are int32 even though Spring Data computes them as long.
        if (p.getOffset() > Integer.MAX_VALUE) {
            long total = u.isPlatformAdmin() ? accounts.count()
                    : u.merchantId() == null ? 0 : accounts.countByMerchantId(u.merchantId());
            return PageResponse.of(new PageImpl<>(List.of(), p, total));
        }
        if (u.isPlatformAdmin()) {
            return PageResponse.of(accounts.findAll(p).map(AccountResponse::from));
        }
        if (u.merchantId() == null) {
            return PageResponse.of(Page.empty(p));
        }
        return PageResponse.of(accounts.findByMerchantId(u.merchantId(), p).map(AccountResponse::from));
    }
}
