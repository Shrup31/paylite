package com.paylite.ledger.service;

import com.paylite.ledger.dto.Requests.PayoutRequest;
import com.paylite.ledger.dto.Responses.LedgerResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PayoutService {
    private final LedgerService ledger;

    public LedgerResponse requestPayout(String ref, PayoutRequest r) {
        return ledger.payout(ref, r);
    }
}
