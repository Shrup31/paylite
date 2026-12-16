package com.paylite.invoices.service;

import com.paylite.invoices.domain.Invoice;
import com.paylite.invoices.domain.InvoiceItem;
import com.paylite.invoices.domain.InvoiceStatus;
import com.paylite.invoices.domain.PaymentLink;
import com.paylite.invoices.dto.PayRequest;
import com.paylite.invoices.exception.ApiException;
import com.paylite.invoices.repository.InvoiceEventRepository;
import com.paylite.invoices.repository.InvoiceRepository;
import com.paylite.invoices.repository.PaymentLinkRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class InvoiceServiceTest {

    private UUID invoiceId;
    private final UUID merchantId = UUID.randomUUID();

    @Mock
    private InvoiceRepository invoiceRepository;
    @Mock
    private PaymentLinkRepository paymentLinkRepository;
    @Mock
    private InvoiceEventRepository eventRepository;
    @Mock
    private ExchangeRateService exchangeRateService;
    @Mock
    private PaymentClient paymentClient;
    @Mock
    private EmailSender emailSender;

    private InvoiceService invoiceService;
    private Invoice invoice;

    @BeforeEach
    void setUp() {
        invoiceService = new InvoiceService(invoiceRepository, paymentLinkRepository, eventRepository,
                new InvoicePricingCalculator(), exchangeRateService, paymentClient, emailSender,
                new BigDecimal("0.18"), "http://localhost:8084");
        invoice = Invoice.builder(merchantId, "Customer", "customer@example.test", "INR",
                        LocalDate.now().plusDays(3))
                .items(List.of(new InvoiceItem("Service", 1, new BigDecimal("100.00"))))
                .totals(new BigDecimal("0.18"), new BigDecimal("100.00"), new BigDecimal("18.00"),
                        new BigDecimal("118.00"))
                .build();
        invoice.send();
        invoiceId = invoice.getId();
        lenient().when(invoiceRepository.findByIdForUpdate(invoiceId)).thenReturn(Optional.of(invoice));
        lenient().when(paymentLinkRepository.findByTokenHash(anyString()))
                .thenReturn(Optional.of(new PaymentLink(invoiceId, "hashed-token")));
    }

    @Test
    void declinedPaymentLeavesInvoiceSentAndRecordsFailureCode() {
        when(paymentClient.pay(any())).thenReturn(new PaymentClient.PaymentResult(
                UUID.randomUUID(), PaymentClient.PaymentStatus.FAILED, "CARD_DECLINED"));

        var result = invoiceService.pay("A".repeat(43), cardRequest());

        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.code()).isEqualTo("CARD_DECLINED");
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.SENT);
        assertThat(invoice.getLastPaymentFailureCode()).isEqualTo("CARD_DECLINED");
        verify(paymentClient).pay(argThat(request -> request.invoiceId().equals(invoiceId)
                && request.invoiceNumber().equals(invoice.getInvoiceNumber())
                && request.amount().compareTo(new BigDecimal("118.00")) == 0));
        assertThat(invoice.isPaymentOutcomeUnresolved()).isFalse();
    }

    @Test
    void capturedInvoiceRejectsFurtherPayments() {
        when(paymentClient.pay(any())).thenReturn(new PaymentClient.PaymentResult(
                UUID.randomUUID(), PaymentClient.PaymentStatus.CAPTURED, null));

        invoiceService.pay("A".repeat(43), cardRequest());

        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PAID);
        assertThat(invoice.isPaymentOutcomeUnresolved()).isFalse();
        assertThatThrownBy(() -> invoiceService.pay("A".repeat(43), cardRequest()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("already been paid");
        verify(paymentClient, times(1)).pay(any());
    }

    @Test
    void uncertainPaymentOutcomePreventsCancellation() {
        when(paymentClient.pay(any())).thenThrow(new ApiException(
                org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,
                "PAYMENT_SERVICE_UNAVAILABLE",
                "Payment service is unavailable"));

        assertThatThrownBy(() -> invoiceService.pay("A".repeat(43), cardRequest()))
                .isInstanceOf(ApiException.class);

        assertThat(invoice.isPaymentOutcomeUnresolved()).isTrue();
        when(invoiceRepository.findByIdAndMerchantIdForUpdate(invoiceId, merchantId))
                .thenReturn(Optional.of(invoice));
        assertThatThrownBy(() -> invoiceService.cancel(merchantId, invoiceId))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("payment outcome is unresolved");
    }

    @Test
    void conflictOnRetryDoesNotClearEarlierUnresolvedPayment() {
        invoice.markPaymentOutcomeUnresolved();
        when(paymentClient.pay(any())).thenThrow(new ApiException(
                org.springframework.http.HttpStatus.CONFLICT,
                "PAYMENT_OPERATION_CONFLICT",
                "Payment conflicts with an existing operation"));

        assertThatThrownBy(() -> invoiceService.pay("A".repeat(43), cardRequest()))
                .isInstanceOf(ApiException.class);

        assertThat(invoice.isPaymentOutcomeUnresolved()).isTrue();
    }

    @Test
    void paymentRequestToStringDoesNotExposePaymentCredentials() {
        var request = new PaymentClient.PaymentRequest(invoiceId, merchantId, invoice.getInvoiceNumber(),
                new BigDecimal("118.00"), "INR", "CARD", "4111111111111111", "12", "2030",
                "123", null);

        assertThat(request.toString())
                .contains(invoiceId.toString(), "method=CARD")
                .doesNotContain("4111111111111111", "2030", "123");
        assertThat(cardRequest().toString()).contains("method=CARD")
                .doesNotContain("4111111111111111", "2030", "123");
    }

    private PayRequest cardRequest() {
        return new PayRequest("CARD", "4111111111111111", "12", "2030", "123", null);
    }
}
