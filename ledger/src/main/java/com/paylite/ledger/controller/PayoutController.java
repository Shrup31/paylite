package com.paylite.ledger.controller;

import com.paylite.ledger.generated.api.PayoutApi;
import com.paylite.ledger.generated.model.PayoutRequest;
import com.paylite.ledger.generated.model.LedgerResponse;
import com.paylite.ledger.mapper.LedgerApiMapper;
import com.paylite.ledger.security.LedgerAuthorization;
import com.paylite.ledger.service.PayoutService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Validated
public class PayoutController implements PayoutApi {

    private final PayoutService payouts;

    private final LedgerApiMapper mapper;

    @Override
    @PreAuthorize(LedgerAuthorization.PAYOUT)
    public ResponseEntity<LedgerResponse> payout(
            String idempotencyKey,
            PayoutRequest payoutRequest,
            String xCorrelationId) {

        var internalRequest = mapper.toInternal(
                payoutRequest
        );

        var result = payouts.requestPayout(
                idempotencyKey,
                internalRequest
        );

        HttpStatus status = result.idempotentReplay()
                ? HttpStatus.OK
                : HttpStatus.CREATED;

        return ResponseEntity.status(status)
                .body(mapper.toApi(result));
    }
}