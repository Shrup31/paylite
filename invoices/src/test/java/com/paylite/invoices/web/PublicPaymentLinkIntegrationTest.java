package com.paylite.invoices.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paylite.invoices.domain.Invoice;
import com.paylite.invoices.domain.InvoiceItem;
import com.paylite.invoices.domain.PaymentLink;
import com.paylite.invoices.repository.InvoiceRepository;
import com.paylite.invoices.repository.PaymentLinkRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class PublicPaymentLinkIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private InvoiceRepository invoiceRepository;
    @Autowired
    private PaymentLinkRepository paymentLinkRepository;
    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void unknownTokenReturnsNotFoundProblem() throws Exception {
        mockMvc.perform(get("/api/public/payment-links/" + "X".repeat(43)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_LINK_NOT_FOUND"));
    }

    @Test
    void publicInvoiceHidesMerchantDataAndDeclinedPaymentLeavesItSent() throws Exception {
        String token = "T".repeat(43);
        UUID invoiceId = saveSentInvoice();
        paymentLinkRepository.save(new PaymentLink(invoiceId, hash(token)));

        mockMvc.perform(get("/api/public/payment-links/{token}", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.total").value(118.00))
                .andExpect(jsonPath("$.customerEmail").doesNotExist())
                .andExpect(jsonPath("$.merchantId").doesNotExist());

        mockMvc.perform(post("/api/public/payment-links/{token}/payments", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "method": "CARD",
                                  "cardNumber": "4000000000000002",
                                  "expiryMonth": "12",
                                  "expiryYear": "2030",
                                  "cvv": "123"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.code").value("PAYMENT_DECLINED"));

        var invoice = invoiceRepository.findById(invoiceId).orElseThrow();
        org.assertj.core.api.Assertions.assertThat(invoice.getStatus()).hasToString("SENT");
        org.assertj.core.api.Assertions.assertThat(invoice.getLastPaymentFailureCode()).isEqualTo("PAYMENT_DECLINED");
    }

    private UUID saveSentInvoice() {
        Invoice invoice = Invoice.builder(UUID.randomUUID(), "Customer", "customer@example.test", "INR",
                        LocalDate.now().plusDays(2))
                .items(List.of(new InvoiceItem("Consulting", 1, new BigDecimal("100.00"))))
                .totals(new BigDecimal("0.18"), new BigDecimal("100.00"), new BigDecimal("18.00"),
                        new BigDecimal("118.00"))
                .build();
        invoice.send();
        return invoiceRepository.save(invoice).getId();
    }

    private String hash(String token) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.UTF_8)));
    }
}
