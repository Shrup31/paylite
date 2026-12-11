package com.paylite.ledger.service;

import com.paylite.ledger.dto.Requests.BankName;
import com.paylite.ledger.dto.Responses.AccountResponse;
import com.paylite.ledger.dto.Responses.PageResponse;
import com.paylite.ledger.entity.Account;
import com.paylite.ledger.enums.AccountType;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.NormalBalance;
import com.paylite.ledger.exception.AccountNotFoundException;
import com.paylite.ledger.repository.AccountRepository;
import com.paylite.ledger.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AccountService {
    private final AccountRepository accounts;

    @Transactional
    public Account createMerchantAccount(UUID m, Currency c) {
        return accounts.findByMerchantIdAndCurrencyAndAccountType(m, c, AccountType.MERCHANT_PAYABLE).orElseGet(() -> accounts.save(new Account(m, "Merchant " + m + " payable", AccountType.MERCHANT_PAYABLE, NormalBalance.CREDIT, c)));
    }

    public Account merchantAccount(UUID m, Currency c) {
        return accounts.findByMerchantIdAndCurrencyAndAccountType(m, c, AccountType.MERCHANT_PAYABLE).orElseThrow(() -> new AccountNotFoundException("No " + c + " account for merchant " + m));
    }

    public Account platformAccount(AccountType t, Currency c) {
        return accounts.findFirstByAccountTypeAndCurrency(t, c).orElseThrow(() -> new AccountNotFoundException("Platform account " + t + " " + c + " missing"));
    }

    public Account bankAccount(BankName b, Currency c) {
        return accounts.findByAccountTypeAndAccountNameAndCurrency(AccountType.PLATFORM_BANK, b + " bank", c).orElseThrow(() -> new AccountNotFoundException("Bank account " + b + " " + c + " missing"));
    }

    public Account getForUser(UUID id, CurrentUser u) {
        Account a = accounts.findById(id).orElseThrow(() -> new AccountNotFoundException("No account " + id));
        if (!u.isPlatformAdmin() && !u.ownsMerchant(a.getMerchantId()))
            throw new AccessDeniedException("Not your account");
        return a;
    }

    public PageResponse<AccountResponse> list(CurrentUser u, Pageable p) {
        Page<Account> page = u.isPlatformAdmin() ? accounts.findAll(p) : accounts.findByMerchantId(u.merchantId(), p);
        return PageResponse.of(page.map(AccountResponse::from));
    }
}
