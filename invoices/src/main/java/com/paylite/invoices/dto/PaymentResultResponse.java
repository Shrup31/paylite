package com.paylite.invoices.dto;

import java.util.UUID;

public record PaymentResultResponse(String status, String code, UUID paymentId) {

}
