package com.paylite.payments;

import com.paylite.payments.dto.RefundRequest;
import com.paylite.payments.dto.RefundResponse;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.entity.Refund;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.ledger.LedgerClient;
import com.paylite.payments.repository.PaymentRepository;
import com.paylite.payments.repository.RefundRepository;
import com.paylite.payments.service.IdempotencyService;
import com.paylite.payments.service.PaymentRefundService;
import com.paylite.payments.state.PaymentStateManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentRefundServiceTest {

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private RefundRepository refundRepository;

    @Mock
    private IdempotencyService idempotencyService;

    @Mock
    private PaymentStateManager stateManager;

    @Mock
    private LedgerClient ledgerClient;

    @Mock
    private Payment payment;

    private PaymentRefundService refundService;

    private final UUID merchantId = UUID.randomUUID();
    private final UUID paymentId = UUID.randomUUID();

    private static final String KEY = "refund-test-key";

    private static final Instant NOW =
            Instant.parse("2026-12-14T10:00:00Z");

    @BeforeEach
    void setUp() {

        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

        refundService = new PaymentRefundService(
                paymentRepository,
                refundRepository,
                idempotencyService,
                stateManager,
                ledgerClient,
                clock
        );
    }

    // Configure a payment available for refund.
    private void preparePayment(
            PaymentStatus status,
            String alreadyRefunded
    ) {

        when(paymentRepository.findByIdAndMerchantIdForUpdate(
                paymentId, merchantId))
                .thenReturn(Optional.of(payment));

        when(payment.getStatus()).thenReturn(status);

        when(payment.getAmount())
                .thenReturn(new BigDecimal("1000.00"));

        when(refundRepository.sumRefundedAmount(paymentId))
                .thenReturn(new BigDecimal(alreadyRefunded));
    }

    // Configure the ledger response for a successful refund.
    private void prepareLedger() {

        when(payment.getCurrency()).thenReturn("INR");

        when(ledgerClient.refund(
                any(UUID.class),
                eq(paymentId),
                eq(merchantId),
                eq("INR"),
                any(BigDecimal.class),
                any(BigDecimal.class),
                any(BigDecimal.class)
        )).thenReturn(UUID.randomUUID());
    }

    private RefundResponse refund(String amount) {

        return refundService.refundPayment(
                merchantId,
                paymentId,
                new RefundRequest(new BigDecimal(amount)),
                KEY
        );
    }

    private void assertMoney(
            String expected,
            BigDecimal actual
    ) {

        assertEquals(
                0,
                new BigDecimal(expected).compareTo(actual)
        );
    }

    @Test
    void shouldProcessPartialRefundWithoutFeeReversal() {

        preparePayment(PaymentStatus.CAPTURED, "0.00");
        prepareLedger();

        RefundResponse response = refund("400.00");

        assertMoney("400.00", response.amount());
        assertMoney("0.00", response.fee());
        assertMoney("400.00", response.netAmount());
        assertMoney("400.00", response.totalRefundedAmount());
        assertMoney("600.00", response.remainingRefundableAmount());

        verify(stateManager).partialRefund(payment);

        verify(stateManager, never()).fullRefund(payment);

        verify(refundRepository).save(any(Refund.class));

        verify(ledgerClient).refund(
                eq(response.refundId()),
                eq(paymentId),
                eq(merchantId),
                eq("INR"),
                eq(new BigDecimal("400.00")),
                eq(new BigDecimal("0.00")),
                eq(new BigDecimal("400.00"))
        );
    }

    @Test
    void shouldProcessFullRefundWithoutFeeReversal() {

        preparePayment(PaymentStatus.CAPTURED, "0.00");
        prepareLedger();

        RefundResponse response = refund("1000.00");

        assertMoney("1000.00", response.amount());
        assertMoney("0.00", response.fee());
        assertMoney("1000.00", response.netAmount());
        assertMoney("0.00", response.remainingRefundableAmount());

        verify(stateManager).fullRefund(payment);

        verify(stateManager, never()).partialRefund(payment);

        verify(refundRepository).save(any(Refund.class));
    }

    @Test
    void shouldCompleteRemainingRefund() {

        preparePayment(
                PaymentStatus.PARTIALLY_REFUNDED,
                "700.00"
        );

        prepareLedger();

        RefundResponse response = refund("300.00");

        assertMoney("1000.00", response.totalRefundedAmount());
        assertMoney("0.00", response.remainingRefundableAmount());
        assertMoney("0.00", response.fee());

        verify(stateManager).fullRefund(payment);
    }

    @Test
    void shouldRejectExcessiveRefund() {

        preparePayment(
                PaymentStatus.PARTIALLY_REFUNDED,
                "700.00"
        );

        assertThrows(
                PaymentException.class,
                () -> refund("400.00")
        );

        verifyNoInteractions(ledgerClient, stateManager);

        verify(refundRepository, never())
                .save(any(Refund.class));
    }

    @Test
    void shouldRejectUnavailablePayment() {

        when(paymentRepository.findByIdAndMerchantIdForUpdate(
                paymentId, merchantId))
                .thenReturn(Optional.empty());

        assertThrows(
                PaymentException.class,
                () -> refund("100.00")
        );

        verifyNoInteractions(
                ledgerClient,
                refundRepository,
                stateManager
        );
    }

    @Test
    void shouldRejectZeroRefundAmount() {

        when(paymentRepository.findByIdAndMerchantIdForUpdate(
                paymentId, merchantId))
                .thenReturn(Optional.of(payment));

        assertThrows(
                PaymentException.class,
                () -> refund("0.00")
        );

        verifyNoInteractions(ledgerClient, refundRepository);
    }

    @Test
    void shouldRejectNegativeRefundAmount() {

        when(paymentRepository.findByIdAndMerchantIdForUpdate(
                paymentId, merchantId))
                .thenReturn(Optional.of(payment));

        assertThrows(
                PaymentException.class,
                () -> refund("-100.00")
        );

        verifyNoInteractions(ledgerClient, refundRepository);
    }

    @Test
    void shouldRejectInvalidDecimalPrecision() {

        when(paymentRepository.findByIdAndMerchantIdForUpdate(
                paymentId, merchantId))
                .thenReturn(Optional.of(payment));

        assertThrows(
                PaymentException.class,
                () -> refund("0.001")
        );

        verifyNoInteractions(ledgerClient, refundRepository);
    }

    @Test
    void shouldRejectRefundBeforeCapture() {

        when(paymentRepository.findByIdAndMerchantIdForUpdate(
                paymentId, merchantId))
                .thenReturn(Optional.of(payment));

        when(payment.getStatus())
                .thenReturn(PaymentStatus.CREATED);

        assertThrows(
                PaymentException.class,
                () -> refund("100.00")
        );

        verifyNoInteractions(
                ledgerClient,
                refundRepository,
                stateManager
        );
    }

    @Test
    void shouldReturnExistingIdempotentResponse() {

        RefundResponse existing = new RefundResponse(
                UUID.randomUUID(),
                paymentId,
                new BigDecimal("400.00"),
                "INR",
                new BigDecimal("0.00"),
                new BigDecimal("400.00"),
                new BigDecimal("400.00"),
                new BigDecimal("600.00"),
                PaymentStatus.PARTIALLY_REFUNDED,
                NOW
        );

        when(paymentRepository.findByIdAndMerchantIdForUpdate(
                paymentId, merchantId))
                .thenReturn(Optional.of(payment));

        when(idempotencyService.findExistingResponse(
                eq(merchantId),
                eq(KEY),
                eq(IdempotencyOperation.REFUND),
                anyString(),
                eq(RefundResponse.class)
        )).thenReturn(Optional.of(existing));

        RefundResponse response = refund("400.00");

        assertSame(existing, response);

        verifyNoInteractions(
                ledgerClient,
                refundRepository,
                stateManager
        );
    }
}