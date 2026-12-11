package com.paylite.ledger.controller;

import com.paylite.ledger.dto.Responses.DailySummaryResponse;
import com.paylite.ledger.dto.Responses.TrialBalanceLine;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.security.CurrentUser;
import com.paylite.ledger.service.ReportService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/ledger/reports")
@RequiredArgsConstructor
public class ReportController {
    private final ReportService reports;

    @GetMapping("/daily-summary")
    public DailySummaryResponse daily(@RequestParam UUID merchantId, @RequestParam Currency currency, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, @AuthenticationPrincipal Jwt jwt) {
        return reports.dailySummary(merchantId, currency, date, CurrentUser.from(jwt));
    }

    @GetMapping("/trial-balance")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('PLATFORM_ADMIN')")
    public List<TrialBalanceLine> trial() {
        return reports.trialBalance();
    }
}
