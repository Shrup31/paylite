package com.paylite.ledger.controller;

import com.paylite.ledger.dto.Responses;
import com.paylite.ledger.generated.api.LedgerApi;
import com.paylite.ledger.generated.model.CaptureRequest;
import com.paylite.ledger.generated.model.RefundRequest;
import com.paylite.ledger.generated.model.ReverseRequest;
import com.paylite.ledger.generated.model.LedgerResponse;
import com.paylite.ledger.mapper.LedgerApiMapper;
import com.paylite.ledger.security.LedgerAuthorization;
import com.paylite.ledger.service.LedgerService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
@Validated
public class LedgerController implements LedgerApi {

    private final LedgerService ledger;

    private final LedgerApiMapper mapper;

    // Common response handling for new and replayed transactions

    private ResponseEntity<LedgerResponse> respond(
            Responses.LedgerResponse result) {

        HttpStatus status = result.idempotentReplay()
                ? HttpStatus.OK
                : HttpStatus.CREATED;

        return ResponseEntity.status(status)
                .body(mapper.toApi(result));
    }

    // 1. CAPTURE PAYMENT

    @Override
    @PreAuthorize(LedgerAuthorization.INTERNAL)
    public ResponseEntity<LedgerResponse> capture(
            String idempotencyKey,
            CaptureRequest captureRequest,
            String xCorrelationId) {

        var internalRequest = mapper.toInternal(
                captureRequest
        );

        var result = ledger.capture(
                idempotencyKey,
                internalRequest
        );

        return respond(result);
    }

    // 2. REFUND PAYMENT

    @Override
    @PreAuthorize(LedgerAuthorization.INTERNAL)
    public ResponseEntity<LedgerResponse> refund(
            String idempotencyKey,
            RefundRequest refundRequest,
            String xCorrelationId) {

        var internalRequest = mapper.toInternal(
                refundRequest
        );

        var result = ledger.refund(
                idempotencyKey,
                internalRequest
        );

        return respond(result);
    }

    // 3. REVERSE TRANSACTION

    @Override
    @PreAuthorize(LedgerAuthorization.REVERSE)
    public ResponseEntity<LedgerResponse> reverse(
            UUID id,
            String idempotencyKey,
            ReverseRequest reverseRequest,
            String xCorrelationId) {

        var internalRequest = mapper.toInternal(
                reverseRequest
        );

        var result = ledger.reverse(
                idempotencyKey,
                id,
                internalRequest
        );

        return respond(result);
    }
}