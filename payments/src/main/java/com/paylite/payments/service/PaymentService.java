package com.paylite.payments.service;

import com.paylite.payments.dto.CreatePaymentRequest;
import com.paylite.payments.dto.CreatePaymentResponse;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.repository.PaymentRepository;
import com.paylite.payments.util.RequestFingerprint;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

@Service
public class PaymentService {

    private final PaymentRepository paymentRepository;
    private final IdempotencyService idempotencyService;
    private final Clock clock;

    public PaymentService(
            PaymentRepository paymentRepository,
            IdempotencyService idempotencyService,
            Clock clock
    ) {
        this.paymentRepository = paymentRepository;
        this.idempotencyService = idempotencyService;
        this.clock = clock;
    }

    @Transactional
    public CreatePaymentResponse createPayment(
            CreatePaymentRequest request,
            String idempotencyKey
    ) {

        // Generate a fingerprint from the request.
        String fingerprint =
                RequestFingerprint.forInitiation(request);

        // Return the original response if already processed.
        Optional<CreatePaymentResponse> existingResponse =
                idempotencyService.findExistingResponse(
                        idempotencyKey,
                        IdempotencyOperation.INITIATE,
                        fingerprint,
                        CreatePaymentResponse.class
                );

        if (existingResponse.isPresent()) {
            return existingResponse.get();
        }

        // Create a new payment.
        Payment payment = new Payment();

        payment.setAmount(request.getAmount());
        payment.setCurrency(request.getCurrency());
        payment.setMethod(request.getMethod());
        payment.setMerchantReference(
                request.getMerchantReference()
        );

        payment.setStatus(PaymentStatus.CREATED);
        payment.setFee(BigDecimal.ZERO.setScale(2));
        payment.setCreatedAt(Instant.now(clock));

        Payment savedPayment =
                paymentRepository.save(payment);

        CreatePaymentResponse response =
                toResponse(savedPayment);

        // Preserve the original response.
        idempotencyService.saveResponse(
                idempotencyKey,
                IdempotencyOperation.INITIATE,
                savedPayment,
                fingerprint,
                response,
                201
        );

        return response;
    }

    private CreatePaymentResponse toResponse(
            Payment payment
    ) {
        CreatePaymentResponse response =
                new CreatePaymentResponse();

        response.setPaymentId(payment.getId());
        response.setAmount(payment.getAmount());
        response.setCurrency(payment.getCurrency());
        response.setMethod(payment.getMethod());
        response.setMerchantReference(
                payment.getMerchantReference()
        );
        response.setStatus(payment.getStatus());
        response.setCreatedAt(payment.getCreatedAt());

        return response;
    }
}