
package com.paylite.invoices.service;

import java.math.BigDecimal;
import java.util.UUID;

public interface PaymentClient {

    PaymentResult pay(PaymentRequest request);

    record PaymentRequest(
            UUID invoiceId,
            UUID merchantId,
            String invoiceNumber,
            BigDecimal amount,
            String currency,
            String method,
            String cardNumber,
            String expiryMonth,
            String expiryYear,
            String cvv,
            String upiId) {
    }

    record PaymentResult(UUID paymentId, PaymentStatus status, String code) {
    }

    enum PaymentStatus {
        CAPTURED,
        FAILED
    }
}
