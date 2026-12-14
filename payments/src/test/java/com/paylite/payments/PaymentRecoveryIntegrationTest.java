package com.paylite.payments;

import com.paylite.payments.dto.ConfirmPaymentRequest;
import com.paylite.payments.dto.ConfirmPaymentResponse;
import com.paylite.payments.dto.CreatePaymentRequest;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.integration.ledger.LedgerClient;
import com.paylite.payments.repository.PaymentAttemptRepository;
import com.paylite.payments.repository.PaymentRepository;
import com.paylite.payments.service.PaymentService;
import com.paylite.payments.service.PaymentConfirmationService;
import com.paylite.payments.service.PaymentCancellationService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = "paylite.ledger.mode=fake")
class PaymentRecoveryIntegrationTest {

    private static final UUID MERCHANT_ID =
            UUID.fromString("550e8400-e29b-41d4-a716-446655440000");

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private PaymentConfirmationService confirmationService;

    @Autowired
    private PaymentCancellationService cancellationService;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private PaymentAttemptRepository attemptRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private LedgerClient ledgerClient;

    // Verify failed Ledger capture preserves successful authorization.
    @Test
    void shouldRemainAuthorizedWhenLedgerFails() {

        UUID paymentId = createPayment();

        simulateLedgerFailure(paymentId);

        PaymentException exception = assertThrows(
                PaymentException.class,
                () -> confirm(paymentId, newKey())
        );

        assertEquals(
                HttpStatus.SERVICE_UNAVAILABLE,
                exception.getStatus()
        );

        assertEquals("LEDGER_UNAVAILABLE", exception.getCode());
        assertEquals(PaymentStatus.AUTHORIZED, statusOf(paymentId));
    }

    // Verify retry captures without repeating network authorization.
    @Test
    void shouldRecoverWithoutDuplicateAuthorization() {

        UUID paymentId = createPayment();
        String key = newKey();

        long attemptsBefore = attemptRepository.count();

        when(ledgerClient.capture(
                eq(paymentId),
                eq(MERCHANT_ID),
                eq("INR"),
                eq(new BigDecimal("1000.00")),
                eq(new BigDecimal("20.00")),
                eq(new BigDecimal("980.00"))
        ))
                .thenThrow(ledgerUnavailable())
                .thenReturn(UUID.randomUUID());

        assertThrows(
                PaymentException.class,
                () -> confirm(paymentId, key)
        );

        assertEquals(PaymentStatus.AUTHORIZED, statusOf(paymentId));

        ConfirmPaymentResponse response = confirm(paymentId, key);

        assertEquals(PaymentStatus.CAPTURED, response.getStatus());
        assertEquals(PaymentStatus.CAPTURED, statusOf(paymentId));
        assertEquals(attemptsBefore + 1, attemptRepository.count());

        verify(ledgerClient, times(2)).capture(
                paymentId,
                MERCHANT_ID,
                "INR",
                new BigDecimal("1000.00"),
                new BigDecimal("20.00"),
                new BigDecimal("980.00")
        );
    }

    // Verify completed confirmations never call Ledger again.
    @Test
    void shouldReplayCompletedCapture() {

        UUID paymentId = createPayment();
        String key = newKey();

        simulateLedgerSuccess(paymentId);

        ConfirmPaymentResponse first = confirm(paymentId, key);
        ConfirmPaymentResponse second = confirm(paymentId, key);

        assertEquals(PaymentStatus.CAPTURED, first.getStatus());
        assertEquals(PaymentStatus.CAPTURED, second.getStatus());

        assertEquals(
                objectMapper.writeValueAsString(first),
                objectMapper.writeValueAsString(second)
        );

        verify(ledgerClient, times(1)).capture(
                paymentId,
                MERCHANT_ID,
                "INR",
                new BigDecimal("1000.00"),
                new BigDecimal("20.00"),
                new BigDecimal("980.00")
        );
    }

    // Verify cancellation is rejected after authorization.
    @Test
    void shouldRejectCancellationOfAuthorizedPayment() {

        UUID paymentId = createPayment();

        simulateLedgerFailure(paymentId);

        assertThrows(
                PaymentException.class,
                () -> confirm(paymentId, newKey())
        );

        PaymentException exception = assertThrows(
                PaymentException.class,
                () -> cancellationService.cancelPayment(
                        MERCHANT_ID, paymentId
                )
        );

        assertEquals("INVALID_PAYMENT_STATUS", exception.getCode());
        assertEquals(PaymentStatus.AUTHORIZED, statusOf(paymentId));
    }

    // Verify cancelled payments cannot be confirmed.
    @Test
    void shouldRejectConfirmationOfCancelledPayment() {

        UUID paymentId = createPayment();

        cancellationService.cancelPayment(MERCHANT_ID, paymentId);

        PaymentException exception = assertThrows(
                PaymentException.class,
                () -> confirm(paymentId, newKey())
        );

        assertEquals("INVALID_PAYMENT_STATUS", exception.getCode());
        assertEquals(PaymentStatus.CANCELLED, statusOf(paymentId));

        verifyNoInteractions(ledgerClient);
    }

    // Create a payment using the existing initiation workflow.
    private UUID createPayment() {

        CreatePaymentRequest request = new CreatePaymentRequest();

        request.setAmount(new BigDecimal("1000.00"));
        request.setCurrency("INR");
        request.setMethod("CARD");
        request.setMerchantReference(newKey());

        return paymentService.createPayment(
                MERCHANT_ID,
                request,
                newKey()
        ).getPaymentId();
    }

    // Confirm a payment using valid simulator credentials.
    private ConfirmPaymentResponse confirm(
            UUID paymentId,
            String key
    ) {

        String body = """
                {
                    "card": {
                        "number": "4111111111111111",
                        "expiryMonth": 12,
                        "expiryYear": 2099,
                        "cvv": "123"
                    }
                }
                """;

        ConfirmPaymentRequest request = objectMapper.readValue(
                body,
                ConfirmPaymentRequest.class
        );

        return confirmationService.confirmPayment(
                MERCHANT_ID,
                paymentId,
                request,
                key
        );
    }

    private PaymentStatus statusOf(UUID paymentId) {

        return paymentRepository.findById(paymentId)
                .orElseThrow()
                .getStatus();
    }

    private void simulateLedgerFailure(UUID paymentId) {

        when(ledgerClient.capture(
                eq(paymentId),
                eq(MERCHANT_ID),
                eq("INR"),
                any(BigDecimal.class),
                any(BigDecimal.class),
                any(BigDecimal.class)
        )).thenThrow(ledgerUnavailable());
    }

    private void simulateLedgerSuccess(UUID paymentId) {

        when(ledgerClient.capture(
                eq(paymentId),
                eq(MERCHANT_ID),
                eq("INR"),
                any(BigDecimal.class),
                any(BigDecimal.class),
                any(BigDecimal.class)
        )).thenReturn(UUID.randomUUID());
    }

    private PaymentException ledgerUnavailable() {

        return new PaymentException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "LEDGER_UNAVAILABLE",
                "Ledger transaction could not be completed."
        );
    }

    private String newKey() {
        return UUID.randomUUID().toString();
    }
}