package com.paylite.ledger.controller;

import com.paylite.ledger.generated.api.ReportApi;
import com.paylite.ledger.generated.model.Currency;
import com.paylite.ledger.generated.model.DailySummaryResponse;
import com.paylite.ledger.generated.model.TrialBalanceLine;
import com.paylite.ledger.mapper.LedgerApiMapper;
import com.paylite.ledger.security.LedgerAuthorization;
import com.paylite.ledger.security.CurrentUserProvider;
import com.paylite.ledger.service.ReportService;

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
public class ReportController implements ReportApi {

    private final ReportService reports;

    private final LedgerApiMapper mapper;

    private final CurrentUserProvider currentUserProvider;

    // 1. DAILY MERCHANT SUMMARY

    @Override
    @PreAuthorize(LedgerAuthorization.READ)
    public ResponseEntity<DailySummaryResponse> daily(
            UUID merchantId,
            Currency currency,
            LocalDate date,
            String xCorrelationId) {

        var internalCurrency = mapper.toInternal(currency);

        var result = reports.dailySummary(
                merchantId,
                internalCurrency,
                date,
                currentUserProvider.get()
        );

        return ResponseEntity.ok(
                mapper.toApi(result)
        );
    }

    // 2. TRIAL BALANCE REPORT

    @Override
    @PreAuthorize(LedgerAuthorization.TRIAL)
    public ResponseEntity<List<TrialBalanceLine>> trial(
            String xCorrelationId) {

        var result = reports.trialBalance();

        return ResponseEntity.ok(
                mapper.toApiTrialBalance(result)
        );
    }
}