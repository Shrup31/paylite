package com.paylite.payments.service;

import com.paylite.payments.dto.CreatePaymentRequest;
import com.paylite.payments.dto.CreatePaymentResponse;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.repository.PaymentRepository;
import com.paylite.payments.util.RequestFingerprint;

import org.springframework.stereotype.Service;//registers class as service
import org.springframework.transaction.PlatformTransactionManager;//manages transAction creation,commit,rollblack
import org.springframework.transaction.TransactionDefinition;//define transaction behaviour
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
public class PaymentService {
    //Using Transaction template for ACID
    private final PaymentRepository paymentRepository;
    private final IdempotencyService idempotencyService;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;
    //DI
    public PaymentService(
            PaymentRepository paymentRepository,
            IdempotencyService idempotencyService,
            Clock clock,
            PlatformTransactionManager transactionManager
    ) {
        this.paymentRepository = paymentRepository;
        this.idempotencyService = idempotencyService;
        this.clock = clock;

        this.transactionTemplate =
                new TransactionTemplate(transactionManager);

        this.transactionTemplate.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
    }

    // Initiate a payment and safely handle concurrent requests.
    public CreatePaymentResponse createPayment(
            UUID merchantId,
            CreatePaymentRequest request,
            String idempotencyKey
    ) {
        String fingerprint =
                RequestFingerprint.forInitiation(request);

        try {
            return transactionTemplate.execute(status ->
                    initiatePayment(
                            merchantId,
                            request,
                            idempotencyKey,
                            fingerprint
                    )
            );

        } catch (PaymentException exception) {

            if (!"IDEMPOTENCY_CONFLICT".equals(
                    exception.getCode())) {
                throw exception;
            }

            // Retrieve the winning response after rollback.
            return transactionTemplate.execute(status ->
                    findExistingResponse(
                            merchantId,
                            idempotencyKey,
                            fingerprint
                    ).orElseThrow(() -> exception)
            );
        }
    }
    //private helper class
    // Create the payment and idempotency record atomically.
    private CreatePaymentResponse initiatePayment(
            UUID merchantId,
            CreatePaymentRequest request,
            String idempotencyKey,
            String fingerprint
    ) {
        Optional<CreatePaymentResponse> existingResponse =
                findExistingResponse(
                        merchantId,
                        idempotencyKey,
                        fingerprint
                );

        if (existingResponse.isPresent()) {
            return existingResponse.get();
        }

        Payment payment = new Payment();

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

        // Store the original response in the same transaction.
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

    // Retrieve a completed response within the merchant's scope.
    private Optional<CreatePaymentResponse> findExistingResponse(
            UUID merchantId,
            String idempotencyKey,
            String fingerprint
    ) {
        return idempotencyService.findExistingResponse(
                merchantId,
                idempotencyKey,
                IdempotencyOperation.INITIATE,
                fingerprint,
                CreatePaymentResponse.class
        );
    }

    // Convert the payment entity into its response DTO.
    private CreatePaymentResponse toResponse(Payment payment) {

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