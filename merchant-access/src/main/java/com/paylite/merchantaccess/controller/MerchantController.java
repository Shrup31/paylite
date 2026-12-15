package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.generated.api.MerchantRegistrationApi;
import com.paylite.merchantaccess.generated.dto.MerchantRegistrationRequest;
import com.paylite.merchantaccess.generated.dto.MerchantRegistrationResponse;
import com.paylite.merchantaccess.service.MerchantService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

import java.time.ZoneOffset;

@RestController
public class MerchantController implements MerchantRegistrationApi {

    private final MerchantService merchantService;
    private final RequestValidator validator;

    public MerchantController(MerchantService merchantService, RequestValidator validator) {
        this.merchantService = merchantService;
        this.validator = validator;
    }

    @Override
    public ResponseEntity<MerchantRegistrationResponse> registerMerchant(
            MerchantRegistrationRequest request, String xCorrelationId) {
        var input = new com.paylite.merchantaccess.dto.request.MerchantRegistrationRequest(
                request.getMerchantName(), request.getMerchantEmail(), request.getAdminName(),
                request.getAdminEmail(), request.getPassword());
        var registered = merchantService.register(validator.validate(input));
        return ResponseEntity.status(HttpStatus.CREATED).body(new MerchantRegistrationResponse(
                registered.merchantId(), registered.adminUserId(), registered.merchantName(),
                registered.merchantEmail(), MerchantRegistrationResponse.StatusEnum.valueOf(registered.status().name()),
                registered.createdAt().atOffset(ZoneOffset.UTC)));
    }
}
