package com.paylite.invoices.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "paylite.payment.mode", havingValue = "fake", matchIfMissing = true)
public class FakePaymentClient implements PaymentClient {

    private static final String SUCCESS_CARD = "4111111111111111";
    private static final String SUCCESS_UPI = "success@paylite";

    @Override
    public PaymentResult pay(PaymentRequest request) {
        UUID paymentId = UUID.nameUUIDFromBytes((request.invoiceId() + ":payment").getBytes(StandardCharsets.UTF_8));
        boolean success = "CARD".equals(request.method())
                ? SUCCESS_CARD.equals(request.cardNumber())
                : SUCCESS_UPI.equalsIgnoreCase(request.upiId());
        return success
                ? new PaymentResult(paymentId, PaymentStatus.CAPTURED, null)
                : new PaymentResult(paymentId, PaymentStatus.FAILED, "PAYMENT_DECLINED");
    }
}
