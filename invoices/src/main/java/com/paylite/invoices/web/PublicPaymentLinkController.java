package com.paylite.invoices.web;

import com.paylite.invoices.dto.PayRequest;
import com.paylite.invoices.dto.PaymentResultResponse;
import com.paylite.invoices.dto.PublicInvoiceResponse;
import com.paylite.invoices.service.InvoiceService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/public/payment-links")
public class PublicPaymentLinkController {

    private final InvoiceService invoiceService;

    public PublicPaymentLinkController(InvoiceService invoiceService) {
        this.invoiceService = invoiceService;
    }

    @GetMapping("/{token}")
    public PublicInvoiceResponse get(@PathVariable String token) {
        return invoiceService.getPublicInvoice(token);
    }

    @PostMapping("/{token}/payments")
    public PaymentResultResponse pay(@PathVariable String token, @Valid @RequestBody PayRequest request) {
        return invoiceService.pay(token, request);
    }
}
