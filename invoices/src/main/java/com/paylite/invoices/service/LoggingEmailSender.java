package com.paylite.invoices.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

@Component
public class LoggingEmailSender implements EmailSender {

    private static final Logger LOGGER = LoggerFactory.getLogger(LoggingEmailSender.class);

    @Override
    public void sendInvoice(String recipient, String customerName, BigDecimal total, String currency,
                            String paymentUrl) {
        LOGGER.info("Development invoice email prepared; payment link redacted");
    }
}
