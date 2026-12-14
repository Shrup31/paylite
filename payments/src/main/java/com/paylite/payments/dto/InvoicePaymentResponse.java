package com.paylite.payments.dto;

import com.paylite.payments.entity.PaymentStatus;
import java.util.UUID;

public record InvoicePaymentResponse(

        UUID paymentId,
        PaymentStatus status,
        String code

) {
}