package com.paylite.payments.dto;

import java.util.UUID;
import com.paylite.payments.entity.PaymentStatus;

public record InvoicePaymentResponse(UUID paymentId, PaymentStatus status, String code) {
}