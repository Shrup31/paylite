
package com.paylite.payments.service;

import com.paylite.payments.dto.CardPaymentRequest;
import com.paylite.payments.dto.ConfirmPaymentRequest;
import com.paylite.payments.dto.ConfirmPaymentResponse;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentAttempt;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.fee.FeeCalculatorFactory;
import com.paylite.payments.ledger.LedgerClient;
import com.paylite.payments.network.*;
import com.paylite.payments.repository.PaymentAttemptRepository;
import com.paylite.payments.repository.PaymentRepository;
import com.paylite.payments.state.PaymentStateManager;
import com.paylite.payments.util.RequestFingerprint;
import com.paylite.payments.validation.CardValidator;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
public class PaymentConfirmationService {

    private final PaymentRepository paymentRepository;
    private final PaymentAttemptRepository attemptRepository;
    private final IdempotencyService idempotencyService;
    private final CardValidator cardValidator;
    private final PaymentNetworkFactory networkFactory;
    private final PaymentStateManager stateManager;
    private final FeeCalculatorFactory feeFactory;
    private final LedgerClient ledgerClient;
    private final Clock clock;

    public PaymentConfirmationService(
            PaymentRepository paymentRepository,
            PaymentAttemptRepository attemptRepository,
            IdempotencyService idempotencyService,
            CardValidator cardValidator,
            PaymentNetworkFactory networkFactory,
            PaymentStateManager stateManager,
            FeeCalculatorFactory feeFactory,
            LedgerClient ledgerClient,
            Clock clock
    ) {
        this.paymentRepository = paymentRepository;
        this.attemptRepository = attemptRepository;
        this.idempotencyService = idempotencyService;
        this.cardValidator = cardValidator;
        this.networkFactory = networkFactory;
        this.stateManager = stateManager;
        this.feeFactory = feeFactory;
        this.ledgerClient = ledgerClient;
        this.clock = clock;
    }

    @Transactional
    public ConfirmPaymentResponse confirmPayment(
            UUID merchantId,
            UUID paymentId,
            ConfirmPaymentRequest request,
            String idempotencyKey
    ) {

        // 1. Retrieve and lock the merchant-owned payment.
        Payment payment = paymentRepository
                .findByIdAndMerchantIdForUpdate(
                        paymentId, merchantId
                )
                .orElseThrow(() -> new PaymentException(
                        HttpStatus.NOT_FOUND,
                        "PAYMENT_NOT_FOUND",
                        "Payment not found."
                ));

        // 2. Check idempotency within the merchant's scope.
        String fingerprint =
                RequestFingerprint.forConfirmation(paymentId);

        Optional<ConfirmPaymentResponse> existingResponse =
                idempotencyService.findExistingResponse(
                        merchantId,
                        idempotencyKey,
                        IdempotencyOperation.CONFIRM,
                        fingerprint,
                        ConfirmPaymentResponse.class
                );

        if (existingResponse.isPresent()) {
            return existingResponse.get();
        }

        // 3. Validate payment details and credentials.
        validatePayment(payment);

        PaymentNetworkRequest networkRequest =
                buildNetworkRequest(payment, request);

        // 4. Authorize the payment using the network simulator.
        PaymentNetworkResult result = networkFactory
                .getNetwork(payment.getMethod())
                .authorize(networkRequest);

        Instant confirmedAt = Instant.now(clock);

        // 5. Record the payment attempt without sensitive card details.
        String cardLastFour = null;

        if ("CARD".equals(payment.getMethod())) {
            String number = request.getCard().getNumber();

            cardLastFour =
                    number.substring(number.length() - 4);
        }

        PaymentAttempt attempt = new PaymentAttempt(
                payment,
                result,
                cardLastFour,
                confirmedAt
        );

        attemptRepository.save(attempt);

        // 6. Initialize financial values.
        BigDecimal zero = BigDecimal.ZERO
                .setScale(2, RoundingMode.UNNECESSARY);

        BigDecimal fee = zero;
        BigDecimal netAmount = zero;
        String failureReason = null;

        // 7. Process the network authorization result.
        if (result == PaymentNetworkResult.SUCCESS) {

            stateManager.authorize(payment);

            fee = feeFactory
                    .getCalculator(payment.getMethod())
                    .calculate(payment.getAmount());

            netAmount = payment.getAmount()
                    .subtract(fee)
                    .setScale(2, RoundingMode.UNNECESSARY);

            // Send the financial details to the ledger client.
            ledgerClient.capture(
                    payment.getId(),
                    payment.getCurrency(),
                    payment.getAmount(),
                    fee,
                    netAmount
            );

            payment.setFee(fee);

            stateManager.capture(payment);

        } else {

            stateManager.fail(payment);

            failureReason = attempt.getResult().name();
        }

        // 8. Save the updated payment.
        paymentRepository.save(payment);

        // 9. Build the confirmation response.
        ConfirmPaymentResponse response =
                new ConfirmPaymentResponse(
                        payment.getId(),
                        payment.getStatus(),
                        payment.getAmount(),
                        payment.getCurrency(),
                        payment.getMethod(),
                        payment.getMerchantReference(),
                        fee,
                        netAmount,
                        failureReason,
                        confirmedAt
                );

        // 10. Store the original response for idempotency.
        idempotencyService.saveResponse(
                idempotencyKey,
                IdempotencyOperation.CONFIRM,
                payment,
                fingerprint,
                response,
                HttpStatus.OK.value()
        );

        return response;
    }

    // Validate the payment before confirmation.
    private void validatePayment(Payment payment) {

        if (payment.getStatus() != PaymentStatus.CREATED) {
            throw new PaymentException(
                    HttpStatus.CONFLICT,
                    "INVALID_PAYMENT_STATUS",
                    "Only CREATED payments can be confirmed."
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

        if (payment.getAmount()
                .stripTrailingZeros().scale() > 2) {

            throw new PaymentException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID_AMOUNT",
                    "Amount cannot have more than two decimal places."
            );
        }
    }

    // Build the network request according to the payment method.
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
            if (!cardValidator.isValidCardNumber(
                    card.getNumber())) {

                throw new PaymentException(
                        HttpStatus.BAD_REQUEST,
                        "INVALID_CARD_NUMBER",
                        "Card number failed validation."
                );
            }

            // Validate the card expiry date.
            if (!cardValidator.isValidExpiryDate(
                    card.getExpiryMonth(),
                    card.getExpiryYear())) {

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

    // Return a consistent error when credentials do not match.
    private PaymentException methodMismatch() {

        return new PaymentException(
                HttpStatus.BAD_REQUEST,
                "PAYMENT_METHOD_MISMATCH",
                "Credentials do not match the payment method."
        );
    }
}
