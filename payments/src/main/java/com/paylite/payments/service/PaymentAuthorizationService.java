package com.paylite.payments.service;

import com.paylite.payments.dto.CardPaymentRequest;
import com.paylite.payments.dto.ConfirmPaymentRequest;
import com.paylite.payments.dto.ConfirmPaymentResponse;
import com.paylite.payments.entity.*;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.fee.FeeCalculatorFactory;
import com.paylite.payments.network.*;
import com.paylite.payments.repository.PaymentAttemptRepository;
import com.paylite.payments.repository.PaymentRepository;
import com.paylite.payments.state.PaymentStateManager;
import com.paylite.payments.util.RequestFingerprint;
import com.paylite.payments.validation.CardValidator;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
public class PaymentAuthorizationService {

    private final PaymentRepository paymentRepository;
    private final PaymentAttemptRepository attemptRepository;
    private final IdempotencyService idempotencyService;
    private final CardValidator cardValidator;
    private final PaymentNetworkFactory networkFactory;
    private final PaymentStateManager stateManager;
    private final FeeCalculatorFactory feeFactory;
    private final Clock clock;

    public PaymentAuthorizationService(
            PaymentRepository paymentRepository,
            PaymentAttemptRepository attemptRepository,
            IdempotencyService idempotencyService,
            CardValidator cardValidator,
            PaymentNetworkFactory networkFactory,
            PaymentStateManager stateManager,
            FeeCalculatorFactory feeFactory,
            Clock clock
    ) {
        this.paymentRepository = paymentRepository;
        this.attemptRepository = attemptRepository;
        this.idempotencyService = idempotencyService;
        this.cardValidator = cardValidator;
        this.networkFactory = networkFactory;
        this.stateManager = stateManager;
        this.feeFactory = feeFactory;
        this.clock = clock;
    }

    // Authorizes a payment in an independent database transaction.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void authorizePayment(
            UUID merchantId,
            UUID paymentId,
            ConfirmPaymentRequest request,
            String idempotencyKey
    ) {

        // Lock the merchant-owned payment to prevent concurrent authorization.
        Payment payment = paymentRepository
                .findByIdAndMerchantIdForUpdate(
                        paymentId,
                        merchantId
                )
                .orElseThrow(() -> new PaymentException(
                        HttpStatus.NOT_FOUND,
                        "PAYMENT_NOT_FOUND",
                        "Payment not found."
                ));

        String fingerprint =
                RequestFingerprint.forConfirmation(paymentId);

        Optional<IdempotencyKey> existingOperation =
                idempotencyService.findOperation(
                        merchantId,
                        idempotencyKey,
                        IdempotencyOperation.CONFIRM,
                        fingerprint
                );

        // Skip authorization when the original operation already exists.
        if (existingOperation.isPresent()) {

            IdempotencyKey operation = existingOperation.get();

            if (operation.isCompleted()) {
                return;
            }

            if (payment.getStatus() == PaymentStatus.AUTHORIZED) {
                return;
            }

            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "INVALID_PAYMENT_STATUS",
                    "Pending confirmation cannot be resumed."
            );
        }

        // Reject confirmation of an already processed payment.
        validatePayment(payment);

        PaymentNetworkRequest networkRequest =
                buildNetworkRequest(payment, request);

        // Reserve the key before performing authorization.
        IdempotencyKey operation =
                idempotencyService.reserveOperation(
                        idempotencyKey,
                        IdempotencyOperation.CONFIRM,
                        payment,
                        fingerprint
                );

        PaymentNetworkResult result = networkFactory
                .getNetwork(payment.getMethod())
                .authorize(networkRequest);

        Instant authorizedAt = Instant.now(clock);

        // Retain only the last four digits of the card number.
        String cardLastFour = null;

        if ("CARD".equals(payment.getMethod())) {
            String number = request.getCard().getNumber();
            cardLastFour = number.substring(number.length() - 4);
        }

        PaymentAttempt attempt = new PaymentAttempt(
                payment,
                result,
                cardLastFour,
                authorizedAt
        );

        attemptRepository.save(attempt);

        // Persist successful authorization before Ledger communication.
        if (result == PaymentNetworkResult.SUCCESS) {

            stateManager.authorize(payment);

            BigDecimal fee = feeFactory
                    .getCalculator(payment.getMethod())
                    .calculate(payment.getAmount());

            payment.setFee(fee);

            paymentRepository.save(payment);

            return;
        }

        // Complete unsuccessful authorization without calling Ledger.
        stateManager.fail(payment);

        BigDecimal zero = BigDecimal.ZERO.setScale(2);

        payment.setFee(zero);

        paymentRepository.save(payment);

        ConfirmPaymentResponse response =
                new ConfirmPaymentResponse(
                        payment.getId(),
                        payment.getStatus(),
                        payment.getAmount(),
                        payment.getCurrency(),
                        payment.getMethod(),
                        payment.getMerchantReference(),
                        zero,
                        zero,
                        result.name(),
                        authorizedAt
                );

        idempotencyService.completeOperation(
                operation,
                response,
                HttpStatus.OK.value()
        );
    }

    // Validates the payment before authorization.
    private void validatePayment(Payment payment) {

        if (payment.getStatus() != PaymentStatus.CREATED) {

            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "INVALID_PAYMENT_STATUS",
                    "Only CREATED payments can be authorized."
            );
        }

        if (payment.getAmount().signum() <= 0) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_AMOUNT",
                    "Payment amount must be greater than zero."
            );
        }

        if (!"INR".equals(payment.getCurrency())
                && !"USD".equals(payment.getCurrency())) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_CURRENCY",
                    "Unsupported payment currency."
            );
        }

        if (payment.getAmount().stripTrailingZeros().scale() > 2) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_AMOUNT",
                    "Amount cannot have more than two decimal places."
            );
        }
    }

    // Builds the network request using the selected payment method.
    private PaymentNetworkRequest buildNetworkRequest(
            Payment payment,
            ConfirmPaymentRequest request
    ) {

        if ("CARD".equals(payment.getMethod())) {

            if (request.getCard() == null
                    || request.getUpi() != null) {

                throw methodMismatch();
            }

            CardPaymentRequest card = request.getCard();

            // Validate the card number using the Luhn algorithm.
            if (!cardValidator.isValidCardNumber(card.getNumber())) {

                throw new PaymentException(
                        HttpStatus.BAD_REQUEST,
                        "INVALID_CARD_NUMBER",
                        "Card number failed validation."
                );
            }

            // Validate the card expiry date.
            if (!cardValidator.isValidExpiryDate(
                    card.getExpiryMonth(),
                    card.getExpiryYear()
            )) {

                throw new PaymentException(
                        HttpStatus.BAD_REQUEST,
                        "CARD_EXPIRED",
                        "Card expiry date is invalid or expired."
                );
            }

            CardCredentials credentials =
                    new CardCredentials(
                            card.getNumber(),
                            card.getExpiryMonth(),
                            card.getExpiryYear(),
                            card.getCvv()
                    );

            return PaymentNetworkRequest.forCard(
                    payment.getId(),
                    payment.getAmount(),
                    payment.getCurrency(),
                    credentials
            );
        }

        if ("UPI".equals(payment.getMethod())) {

            if (request.getUpi() == null
                    || request.getCard() != null) {

                throw methodMismatch();
            }

            UpiCredentials credentials =
                    new UpiCredentials(
                            request.getUpi().getUpiId()
                    );

            return PaymentNetworkRequest.forUpi(
                    payment.getId(),
                    payment.getAmount(),
                    payment.getCurrency(),
                    credentials
            );
        }

        throw new PaymentException(
                HttpStatus.BAD_REQUEST,
                "UNSUPPORTED_PAYMENT_METHOD",
                "Unsupported payment method."
        );
    }

    // Returns a consistent error for mismatched payment credentials.
    private PaymentException methodMismatch() {

        return new PaymentException(
                HttpStatus.BAD_REQUEST,
                "PAYMENT_METHOD_MISMATCH",
                "Credentials do not match the payment method."
        );
    }
}