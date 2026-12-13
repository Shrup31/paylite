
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
import java.util.UUID;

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
            UUID merchantId,
            CreatePaymentRequest request,
            String idempotencyKey
    ) {
        String fingerprint =
                RequestFingerprint.forInitiation(request);

        // Check idempotency within the merchant's scope.
        Optional<CreatePaymentResponse> existingResponse =
                idempotencyService.findExistingResponse(
                        merchantId,
                        idempotencyKey,
                        IdempotencyOperation.INITIATE,
                        fingerprint,
                        CreatePaymentResponse.class
                );

        if (existingResponse.isPresent()) {
            return existingResponse.get();
        }

        Payment payment = new Payment();

        // Assign ownership using the authenticated merchant ID.
        payment.setMerchantId(merchantId);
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
