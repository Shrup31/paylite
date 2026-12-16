package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.generated.api.HealthApi;
import com.paylite.merchantaccess.generated.dto.HealthResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController implements HealthApi {

    @Override
    public ResponseEntity<HealthResponse> health(String xCorrelationId) {
        return ResponseEntity.ok(new HealthResponse(
                HealthResponse.ModuleEnum.MERCHANT_ACCESS, HealthResponse.StatusEnum.UP));
    }
}
