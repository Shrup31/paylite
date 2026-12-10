package com.paylite.ledger.controller;

import com.paylite.ledger.dto.Requests.PayoutRequest;
import com.paylite.ledger.dto.Responses.LedgerResponse;
import com.paylite.ledger.service.PayoutService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/ledger/payouts")
@RequiredArgsConstructor
@Validated
public class PayoutController {
    private final PayoutService payouts;

    @PostMapping
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('PLATFORM_ADMIN')")
    public ResponseEntity<LedgerResponse> payout(@RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String key, @Valid @RequestBody PayoutRequest b) {
        LedgerResponse r = payouts.requestPayout(key, b);
        return ResponseEntity.status(r.idempotentReplay() ? HttpStatus.OK : HttpStatus.CREATED).body(r);
    }
}
