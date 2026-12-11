package com.paylite.ledger.controller;
import org.springframework.data.web.PageableDefault;
import com.paylite.ledger.dto.Requests.CreateAccountRequest;
import com.paylite.ledger.dto.Responses.AccountResponse;
import com.paylite.ledger.dto.Responses.PageResponse;
import com.paylite.ledger.security.CurrentUser;
import com.paylite.ledger.service.AccountService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/ledger/accounts")
@RequiredArgsConstructor
public class AccountController {
    private final AccountService accounts;

    @PostMapping
    @org.springframework.security.access.prepost.PreAuthorize("hasAnyAuthority('ROLE_PLATFORM_ADMIN','LEDGER_POST')")
    public ResponseEntity<AccountResponse> create(@Valid @RequestBody CreateAccountRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).body(AccountResponse.from(accounts.createMerchantAccount(r.merchantId(), r.currency())));
    }

    @GetMapping
    public PageResponse<AccountResponse> list(@AuthenticationPrincipal Jwt jwt, @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable p) {
        return accounts.list(CurrentUser.from(jwt), p);
    }

    @GetMapping("/{id}")
    public AccountResponse get(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return AccountResponse.from(accounts.getForUser(id, CurrentUser.from(jwt)));
    }
}
