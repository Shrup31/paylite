package com.paylite.payments.service;

import java.util.UUID;
import com.paylite.payments.entity.Payment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import com.paylite.payments.dto.CancelPaymentResponse;
import com.paylite.payments.state.PaymentStateManager;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.repository.PaymentRepository;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentCancellationService {

    private final PaymentRepository paymentRepository;
    private final PaymentStateManager paymentStateManager;

    public PaymentCancellationService(PaymentRepository paymentRepository, PaymentStateManager paymentStateManager) {
        this.paymentRepository = paymentRepository;
        this.paymentStateManager = paymentStateManager;
    }

    @Transactional
    public CancelPaymentResponse cancelPayment(UUID merchantId, UUID paymentId) {
        //pessimistic locking
        // Lock the payment to prevent concurrent confirmation or cancellation.
        Payment payment = paymentRepository.findByIdAndMerchantIdForUpdate(paymentId, merchantId)
                .orElseThrow(() -> new PaymentException(HttpStatus.NOT_FOUND, "PAYMENT_NOT_FOUND",
                        "Payment not found: " + paymentId));

        // Validate and perform cancellation through the current payment state.
        paymentStateManager.cancel(payment);

        paymentRepository.save(payment);

        return new CancelPaymentResponse(payment.getId(), payment.getStatus());
    }
}