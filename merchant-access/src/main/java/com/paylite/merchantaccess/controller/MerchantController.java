package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.dto.request.MerchantRegistrationRequest;
import com.paylite.merchantaccess.dto.response.MerchantRegistrationResponse;

import com.paylite.merchantaccess.service.MerchantService;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/merchants")
public class MerchantController {

    private final MerchantService merchantService;


    public MerchantController(
            MerchantService merchantService
    ) {

        this.merchantService = merchantService;
    }


    @PostMapping("/register")
    public ResponseEntity<MerchantRegistrationResponse> register(

            @Valid
            @RequestBody
            MerchantRegistrationRequest request

    ) {

        MerchantRegistrationResponse response =
                merchantService.register(request);

        return ResponseEntity

                .status(HttpStatus.CREATED)

                .body(response);
    }
}