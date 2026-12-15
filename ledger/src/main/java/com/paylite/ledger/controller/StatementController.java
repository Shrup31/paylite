package com.paylite.ledger.controller;

import com.paylite.ledger.config.PaginationAdapter;
import com.paylite.ledger.generated.api.StatementApi;
import com.paylite.ledger.generated.model.StatementPageResponse;
import com.paylite.ledger.mapper.LedgerApiMapper;
import com.paylite.ledger.security.LedgerAuthorization;
import com.paylite.ledger.security.CurrentUserProvider;
import com.paylite.ledger.service.StatementService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@Validated
public class StatementController implements StatementApi {

    private final StatementService service;

    private final LedgerApiMapper mapper;

    private final CurrentUserProvider currentUserProvider;

    private final PaginationAdapter paginationAdapter;

    @Override
    @PreAuthorize(LedgerAuthorization.READ)
    public ResponseEntity<StatementPageResponse> statement(
            UUID id,
            LocalDate from,
            LocalDate to,
            Integer page,
            Integer size,
            List<String> sort,
            String xCorrelationId) {

        var pageable = paginationAdapter.toPageable(
                page,
                size,
                sort
        );

        var result = service.statement(
                id,
                from,
                to,
                pageable,
                currentUserProvider.get()
        );

        return ResponseEntity.ok(
                mapper.toApiStatementPage(result)
        );
    }
}