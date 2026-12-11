package com.paylite.ledger.controller;

import com.paylite.ledger.dto.Responses.BalanceResponse;
import com.paylite.ledger.security.CurrentUser;
import com.paylite.ledger.service.BalanceService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/ledger/accounts/{id}")
@RequiredArgsConstructor
public class BalanceController {
    private final BalanceService balances;

    @GetMapping("/balance")
    public BalanceResponse balance(@PathVariable UUID id, @AuthenticationPrincipal Jwt jwt) {
        return balances.getBalance(id, CurrentUser.from(jwt));
    }
}
