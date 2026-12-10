package com.paylite.ledger.controller;

import com.paylite.ledger.dto.Requests.CaptureRequest;
import com.paylite.ledger.dto.Requests.RefundRequest;
import com.paylite.ledger.dto.Requests.ReverseRequest;
import com.paylite.ledger.dto.Responses.LedgerResponse;
import com.paylite.ledger.service.LedgerService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/ledger")
@RequiredArgsConstructor
@Validated
public class LedgerController {
    private final LedgerService ledger;

    private static ResponseEntity<LedgerResponse> respond(LedgerResponse r) {
        return ResponseEntity.status(r.idempotentReplay() ? HttpStatus.OK : HttpStatus.CREATED).body(r);
    }

    @PostMapping("/capture")
    @org.springframework.security.access.prepost.PreAuthorize("hasAnyAuthority('ROLE_PLATFORM_ADMIN','LEDGER_POST')")
    public ResponseEntity<LedgerResponse> capture(@RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String key, @Valid @RequestBody CaptureRequest b) {
        return respond(ledger.capture(key, b));
    }

    @PostMapping("/refund")
    @org.springframework.security.access.prepost.PreAuthorize("hasAnyAuthority('ROLE_PLATFORM_ADMIN','LEDGER_POST')")
    public ResponseEntity<LedgerResponse> refund(@RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String key, @Valid @RequestBody RefundRequest b) {
        return respond(ledger.refund(key, b));
    }

    @PostMapping("/transactions/{id}/reverse")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('PLATFORM_ADMIN')")
    public ResponseEntity<LedgerResponse> reverse(@PathVariable UUID id, @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String key, @Valid @RequestBody ReverseRequest b) {
        return respond(ledger.reverse(key, id, b));
    }
}
