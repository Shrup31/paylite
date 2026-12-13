package com.paylite.invoices.service;

import java.math.BigDecimal;

public interface EmailSender {

    void sendInvoice(String recipient, String customerName, BigDecimal total, String currency, String paymentUrl);
}
