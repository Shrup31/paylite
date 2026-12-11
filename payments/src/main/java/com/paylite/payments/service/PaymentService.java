package com.paylite.payments.service;

import com.paylite.payments.dto.CreatePaymentRequest;
import com.paylite.payments.dto.CreatePaymentResponse;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.repository.PaymentRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

@Service
public class PaymentService {

    private final PaymentRepository paymentRepository;
    private final IdempotencyService idempotencyService;
    //DI
    public PaymentService(
            PaymentRepository paymentRepository,
            IdempotencyService idempotencyService){
        this.paymentRepository=paymentRepository;
        this.idempotencyService=idempotencyService;
    }
    @Transactional
    public CreatePaymentResponse createPayment(
            CreatePaymentRequest request,
            String idempotencyKey
    ){
        //Checks wheather the key is present or not
        Optional<Payment> existingPayment=
                idempotencyService.findExistingPayment(idempotencyKey);

        if(existingPayment.isPresent()){
            return toResponse(existingPayment.get());
        }
        //Creating a new entity
        Payment payment=new Payment();

        payment.setAmount(request.getAmount());
        payment.setCurrency(request.getCurrency());
        payment.setMethod(request.getMethod());
        payment.setMerchantReference(request.getMerchantReference());

        //Changing the enum payment status
        payment.setStatus(PaymentStatus.CREATED);
        payment.setFee(BigDecimal.ZERO);
        payment.setCreatedAt(Instant.now());

        //Saving Created Entity to db
        Payment savedPayment=paymentRepository.save(payment);

        //Saving Idempotency key
        idempotencyService.saveKey(idempotencyKey, savedPayment);

        //return the response
        return toResponse(savedPayment);
    }

    private CreatePaymentResponse toResponse(Payment payment){
        //Converting entity to respective dto response
        CreatePaymentResponse response=new CreatePaymentResponse();

        //setting response
        response.setPaymentId(payment.getId());
        response.setAmount(payment.getAmount());
        response.setCurrency(payment.getCurrency());
        response.setMethod(payment.getMethod());
        response.setMerchantReference(payment.getMerchantReference());
        response.setStatus(payment.getStatus());
        response.setCreatedAt(payment.getCreatedAt());

        return response;

    }
}
