package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.generated.api.PlatformMerchantApi;
import com.paylite.merchantaccess.generated.dto.MerchantLifecycleResponse;
import com.paylite.merchantaccess.service.MerchantLifecycleService;
import com.paylite.merchantaccess.service.MerchantLifecycleService.Action;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.time.ZoneOffset;
import java.util.UUID;

@RestController
public class PlatformMerchantController implements PlatformMerchantApi {

    private final MerchantLifecycleService lifecycle;
    private final AuthenticatedRequest context;

    public PlatformMerchantController(MerchantLifecycleService lifecycle, AuthenticatedRequest context) {
        this.lifecycle = lifecycle;
        this.context = context;
    }

    @Override
    public ResponseEntity<MerchantLifecycleResponse> approveMerchant(UUID merchantId, String xCorrelationId) {
        return transition(merchantId, Action.APPROVE);
    }

    @Override
    public ResponseEntity<MerchantLifecycleResponse> rejectMerchant(UUID merchantId, String xCorrelationId) {
        return transition(merchantId, Action.REJECT);
    }

    @Override
    public ResponseEntity<MerchantLifecycleResponse> suspendMerchant(UUID merchantId, String xCorrelationId) {
        return transition(merchantId, Action.SUSPEND);
    }

    @Override
    public ResponseEntity<MerchantLifecycleResponse> reactivateMerchant(UUID merchantId, String xCorrelationId) {
        return transition(merchantId, Action.REACTIVATE);
    }

    private ResponseEntity<MerchantLifecycleResponse> transition(UUID merchantId, Action action) {
        var actor = UUID.fromString(context.actor().getClaimAsString("userId"));
        var result = lifecycle.transition(context.requireFullId("merchantId", merchantId), actor, action);
        return ResponseEntity.ok(new MerchantLifecycleResponse(result.merchantId(),
                MerchantLifecycleResponse.StatusEnum.valueOf(result.status().name()),
                result.updatedAt().atOffset(ZoneOffset.UTC)));
    }
}
