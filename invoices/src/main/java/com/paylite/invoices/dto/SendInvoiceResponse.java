package com.paylite.invoices.dto;

import java.time.Instant;

public record SendInvoiceResponse(InvoiceResponse invoice, String paymentUrl, Instant linkCreatedAt) {

}
