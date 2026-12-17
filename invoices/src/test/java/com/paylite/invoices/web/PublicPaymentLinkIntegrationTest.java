package com.paylite.invoices.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paylite.invoices.domain.Invoice;
import com.paylite.invoices.domain.InvoiceItem;
import com.paylite.invoices.domain.InvoiceStatus;
import com.paylite.invoices.domain.PaymentLink;
import com.paylite.invoices.repository.InvoiceRepository;
import com.paylite.invoices.repository.PaymentLinkRepository;
import com.paylite.invoices.service.PaymentClient;
import com.paylite.invoices.service.InvoiceService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Sort;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("h2")
@AutoConfigureMockMvc
class PublicPaymentLinkIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private InvoiceRepository invoiceRepository;
    @Autowired
    private PaymentLinkRepository paymentLinkRepository;
    @Autowired
    private InvoiceService invoiceService;
    @MockBean
    private PaymentClient paymentClient;
    @Autowired
    private ObjectMapper objectMapper;

    @org.junit.jupiter.api.BeforeEach
    void setUpPaymentClient() {
        when(paymentClient.pay(any())).thenReturn(new PaymentClient.PaymentResult(
                UUID.randomUUID(), PaymentClient.PaymentStatus.FAILED, "PAYMENT_DECLINED"));
    }

    @Test
    void unknownTokenReturnsNotFoundProblem() throws Exception {
        mockMvc.perform(get("/api/public/payment-links/" + "X".repeat(43)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_LINK_NOT_FOUND"));
    }

    @Test
    void unauthorizedRequestHasValidatedCorrelationIdInHeaderAndProblem() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/invoices")
                        .header("X-Correlation-Id", "bad value"))
                .andExpect(status().isUnauthorized())
                .andReturn();

        String correlationId = result.getResponse().getHeader("X-Correlation-Id");
        assertThat(correlationId).matches("[A-Za-z0-9._-]{1,64}");
        assertThat(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("correlationId").asText()).isEqualTo(correlationId);
    }

    @Test
    void authenticatedTokenWithoutInvoicePermissionGetsForbidden() throws Exception {
        mockMvc.perform(get("/api/invoices")
                        .with(SecurityMockMvcRequestPostProcessors.jwt()
                                .jwt(jwt -> jwt.claim("role", "PLATFORM_ADMIN")
                                        .claim("userId", UUID.randomUUID().toString())
                                        .claim("merchantId", (String) null)
                                        .claim("permissions", List.of()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void canonicalSortRejectsUnsupportedFields() throws Exception {
        mockMvc.perform(get("/api/invoices")
                        .param("sort", "invoiceNumber,desc")
                        .with(SecurityMockMvcRequestPostProcessors.jwt()
                                .authorities(new SimpleGrantedAuthority("INVOICE_READ"))
                                .jwt(jwt -> jwt.claim("role", "MERCHANT_ADMIN")
                                        .claim("userId", UUID.randomUUID().toString())
                                        .claim("merchantId", UUID.randomUUID().toString())
                                        .claim("permissions", List.of("INVOICE_READ")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_SORT_FIELD"));
    }

    @Test
    void overdueFilterIncludesExpiredSentInvoicesAndSentFilterExcludesThem() {
        UUID merchantId = UUID.randomUUID();
        Invoice expired = buildSentInvoice(merchantId, LocalDate.now().minusDays(1));
        invoiceRepository.save(expired);

        var overdue = invoiceService.list(merchantId, InvoiceStatus.OVERDUE, null, null, null,
                0, 20, "createdAt", Sort.Direction.DESC);
        var sent = invoiceService.list(merchantId, InvoiceStatus.SENT, null, null, null,
                0, 20, "createdAt", Sort.Direction.DESC);

        assertThat(overdue.totalElements()).isEqualTo(1);
        assertThat(overdue.content()).singleElement()
                .extracting("status").isEqualTo(InvoiceStatus.OVERDUE);
        assertThat(sent.totalElements()).isZero();
    }

    @Test
    void uncertainPaymentResponsePersistsPendingStateAndRedactsLinkToken() throws Exception {
        String token = "U".repeat(43);
        UUID invoiceId = invoiceRepository.save(buildSentInvoice(
                UUID.randomUUID(), LocalDate.now().plusDays(2))).getId();
        paymentLinkRepository.save(new PaymentLink(invoiceId, hash(token)));
        when(paymentClient.pay(any())).thenThrow(new com.paylite.invoices.exception.ApiException(
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                "PAYMENT_SERVICE_UNAVAILABLE", "Payment service is unavailable"));

        MvcResult result = mockMvc.perform(post("/api/public/payment-links/{token}/payments", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "method": "CARD",
                                  "cardNumber": "4111111111111111",
                                  "expiryMonth": "12",
                                  "expiryYear": "2030",
                                  "cvv": "123"
                                }
                                """))
                .andExpect(status().isServiceUnavailable())
                .andReturn();

        assertThat(invoiceRepository.findById(invoiceId).orElseThrow().isPaymentOutcomeUnresolved()).isTrue();
        assertThat(result.getResponse().getContentAsString()).doesNotContain(token);
        assertThat(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("instance").asText()).isEqualTo("/api/public/payment-links/redacted/payments");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> invoiceService.cancel(
                invoiceRepository.findById(invoiceId).orElseThrow().getMerchantId(), invoiceId))
                .isInstanceOf(com.paylite.invoices.exception.ApiException.class)
                .hasMessageContaining("payment outcome is unresolved");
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
        return invoiceRepository.save(buildSentInvoice(UUID.randomUUID(), LocalDate.now().plusDays(2))).getId();
    }

    private Invoice buildSentInvoice(UUID merchantId, LocalDate dueDate) {
        Invoice invoice = Invoice.builder(merchantId, "Customer", "customer@example.test", "INR", dueDate)
                .items(List.of(new InvoiceItem("Consulting", 1, new BigDecimal("100.00"))))
                .totals(new BigDecimal("0.18"), new BigDecimal("100.00"), new BigDecimal("18.00"),
                        new BigDecimal("118.00"))
                .build();
        invoice.send();
        return invoice;
    }

    private String hash(String token) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.UTF_8)));
    }
}
