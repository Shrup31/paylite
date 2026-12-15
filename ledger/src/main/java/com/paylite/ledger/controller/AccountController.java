package com.paylite.ledger.controller;

import com.paylite.ledger.config.PaginationAdapter;
import com.paylite.ledger.dto.Responses;
import com.paylite.ledger.generated.api.AccountApi;
import com.paylite.ledger.generated.model.AccountResponse;
import com.paylite.ledger.generated.model.AccountPageResponse;
import com.paylite.ledger.generated.model.CreateAccountRequest;
import com.paylite.ledger.mapper.LedgerApiMapper;
import com.paylite.ledger.security.LedgerAuthorization;
import com.paylite.ledger.security.CurrentUserProvider;
import com.paylite.ledger.service.AccountService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@Validated
public class AccountController implements AccountApi {

    private final AccountService accounts;

    private final LedgerApiMapper mapper;

    private final CurrentUserProvider currentUserProvider;

    private final PaginationAdapter paginationAdapter;

    // 1. CREATE MERCHANT ACCOUNT

    @Override
    @PreAuthorize(LedgerAuthorization.POST)
    public ResponseEntity<AccountResponse> create(
            CreateAccountRequest createAccountRequest,
            String xCorrelationId) {

        var internalRequest = mapper.toInternal(
                createAccountRequest
        );

        var account = accounts.createMerchantAccount(
                internalRequest.merchantId(),
                internalRequest.currency()
        );

        var internalResponse =
                Responses.AccountResponse.from(account);

        return ResponseEntity
                .status(HttpStatus.CREATED)
                .body(mapper.toApi(internalResponse));
    }

    // 2. LIST ACCOUNTS

    @Override
    @PreAuthorize(LedgerAuthorization.READ)
    public ResponseEntity<AccountPageResponse> callList(
            Integer page,
            Integer size,
            List<String> sort,
            String xCorrelationId) {

        var pageable = paginationAdapter.toPageable(
                page,
                size,
                sort
        );

        var result = accounts.list(
                currentUserProvider.get(),
                pageable
        );

        return ResponseEntity.ok(
                mapper.toApiAccountPage(result)
        );
    }

    // 3. GET ACCOUNT BY ID

    @Override
    @PreAuthorize(LedgerAuthorization.READ)
    public ResponseEntity<AccountResponse> get(
            UUID id,
            String xCorrelationId) {

        var account = accounts.getForUser(
                id,
                currentUserProvider.get()
        );

        var internalResponse =
                Responses.AccountResponse.from(account);

        return ResponseEntity.ok(
                mapper.toApi(internalResponse)
        );
    }
}