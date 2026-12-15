package com.paylite.ledger.controller;

import com.paylite.ledger.generated.api.BalanceApi;
import com.paylite.ledger.generated.model.BalanceResponse;
import com.paylite.ledger.mapper.LedgerApiMapper;
import com.paylite.ledger.security.LedgerAuthorization;
import com.paylite.ledger.security.CurrentUserProvider;
import com.paylite.ledger.service.BalanceService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
@Validated
public class BalanceController implements BalanceApi {

    private final BalanceService balances;

    private final LedgerApiMapper mapper;

    private final CurrentUserProvider currentUserProvider;

    @Override
    @PreAuthorize(LedgerAuthorization.READ)
    public ResponseEntity<BalanceResponse> balance(
            UUID id,
            String xCorrelationId) {

        var result = balances.getBalance(
                id,
                currentUserProvider.get()
        );

        return ResponseEntity.ok(
                mapper.toApi(result)
        );
    }
}