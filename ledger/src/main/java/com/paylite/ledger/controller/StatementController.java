package com.paylite.ledger.controller;

import com.paylite.ledger.dto.Responses.PageResponse;
import com.paylite.ledger.dto.Responses.StatementEntryResponse;
import com.paylite.ledger.security.CurrentUser;
import com.paylite.ledger.service.StatementService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/ledger/accounts/{id}")
@RequiredArgsConstructor
public class StatementController {
    private final StatementService service;

    @GetMapping("/statement")
    public PageResponse<StatementEntryResponse> statement(@PathVariable UUID id, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable p, @AuthenticationPrincipal Jwt jwt) {
        return service.statement(id, from, to, p, CurrentUser.from(jwt));
    }
}
