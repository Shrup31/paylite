package com.paylite.payments.service;

import com.paylite.payments.dto.ConfirmPaymentRequest;
import com.paylite.payments.dto.ConfirmPaymentResponse;
import com.paylite.payments.dto.CreatePaymentRequest;
import com.paylite.payments.dto.CreatePaymentResponse;
import com.paylite.payments.dto.InvoiceInitiateRequest;
import com.paylite.payments.dto.InvoicePaymentRequest;
import com.paylite.payments.dto.InvoicePaymentResponse;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.util.RequestFingerprint;
import jakarta.validation.Validator;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

@Service
public class InvoicePaymentService {

  private static final Logger LOGGER = LoggerFactory.getLogger(InvoicePaymentService.class);

  private final PaymentService paymentService;
  private final PaymentConfirmationService confirmationService;
  private final IdempotencyService idempotencyService;
  private final ObjectMapper objectMapper;
  private final Validator validator;

  /**
   * Initializes the dependencies required for invoice payment processing.
   */
  public InvoicePaymentService(PaymentService paymentService, PaymentConfirmationService confirmationService,
      IdempotencyService idempotencyService, ObjectMapper objectMapper,
      Validator validator) {
    this.paymentService = paymentService;
    this.confirmationService = confirmationService;
    this.idempotencyService = idempotencyService;
    this.objectMapper = objectMapper;
    this.validator = validator;
  }

  /**
   * Initiate a payment using the invoice ID as the idempotency key.
   */
  public CreatePaymentResponse initiate(InvoiceInitiateRequest request, String idempotencyKey) {
    validateKey(request.invoiceId(), idempotencyKey);

    LOGGER.debug("Invoice payment initiation requested: merchantId={}", request.merchantId());

    return paymentService.createPayment(request.merchantId(), buildPaymentRequest(request), idempotencyKey);
  }

  /**
   * Confirm an existing invoice payment without creating another payment.
   */
  public InvoicePaymentResponse confirm(UUID paymentId, InvoicePaymentRequest request, String idempotencyKey) {
    validateKey(request.invoiceId(), idempotencyKey);

    LOGGER.debug("Invoice payment confirmation requested: merchantId={}, paymentId={}",
        request.merchantId(), paymentId);

    CreatePaymentRequest paymentRequest = buildPaymentRequest(toInitiateRequest(request));

    CreatePaymentResponse payment = idempotencyService.findExistingResponse(request.merchantId(), idempotencyKey,
            IdempotencyOperation.INITIATE, RequestFingerprint.forInitiation(paymentRequest),
            CreatePaymentResponse.class)
        .orElseThrow(() -> new PaymentException(HttpStatus.NOT_FOUND, "INVOICE_PAYMENT_NOT_FOUND",
            "Invoice payment has not been initiated"));

    if (!payment.getPaymentId().equals(paymentId)) {

      LOGGER.debug("Invoice payment association mismatch: merchantId={}, paymentId={}",
          request.merchantId(), paymentId);

      throw new PaymentException(HttpStatus.CONFLICT, "INVOICE_PAYMENT_MISMATCH",
          "Payment does not belong to this invoice");
    }

    return executeConfirmation(paymentId, request.merchantId(), buildConfirmation(request), idempotencyKey);
  }

  /**
   * Initiate and confirm through a single request.
   */
  public InvoicePaymentResponse pay(InvoicePaymentRequest request, String idempotencyKey) {
    validateKey(request.invoiceId(), idempotencyKey);

    LOGGER.debug("Combined invoice payment requested: merchantId={}", request.merchantId());

    ConfirmPaymentRequest confirmation = buildConfirmation(request);

    CreatePaymentResponse payment = initiate(toInitiateRequest(request), idempotencyKey);

    LOGGER.debug("Invoice initiation stage completed: paymentId={}", payment.getPaymentId());

    return executeConfirmation(payment.getPaymentId(), request.merchantId(), confirmation, idempotencyKey);
  }

  // Reuse the existing payment initiation request.
  private CreatePaymentRequest buildPaymentRequest(InvoiceInitiateRequest request) {
    CreatePaymentRequest paymentRequest = new CreatePaymentRequest();

    paymentRequest.setAmount(request.amount());
    paymentRequest.setCurrency(request.currency());
    paymentRequest.setMethod(request.method());
    paymentRequest.setMerchantReference(request.invoiceNumber());

    validate(paymentRequest);

    return paymentRequest;
  }

  // Reuse the existing payment confirmation workflow.
  private InvoicePaymentResponse executeConfirmation(UUID paymentId, UUID merchantId, ConfirmPaymentRequest request,
      String idempotencyKey) {
    ConfirmPaymentResponse response = confirmationService.confirmPayment(merchantId, paymentId, request,
        idempotencyKey);

    LOGGER.debug("Invoice confirmation stage completed: paymentId={}, status={}", paymentId, response.getStatus());

    return new InvoicePaymentResponse(response.getPaymentId(), response.getStatus(), response.getFailureReason());
  }

  private InvoiceInitiateRequest toInitiateRequest(InvoicePaymentRequest request) {
    return new InvoiceInitiateRequest(request.invoiceId(), request.merchantId(), request.invoiceNumber(),
        request.amount(), request.currency(), request.method());
  }

  // Convert invoice credentials into the existing confirmation DTO.
  private ConfirmPaymentRequest buildConfirmation(InvoicePaymentRequest request) {
    Map<String, Object> body = new HashMap<>();

    if ("CARD".equals(request.method())) {

      if (request.upiId() != null) {
        throw invalidCredentials();
      }

      Map<String, Object> card = new HashMap<>();

      card.put("number", request.cardNumber());
      card.put("expiryMonth", request.expiryMonth());
      card.put("expiryYear", request.expiryYear());
      card.put("cvv", request.cvv());

      body.put("card", card);

    } else if ("UPI".equals(request.method())) {

      if (request.cardNumber() != null || request.expiryMonth() != null || request.expiryYear() != null
          || request.cvv() != null) {
        throw invalidCredentials();
      }

      Map<String, Object> upi = new HashMap<>();
      upi.put("upiId", request.upiId());

      body.put("upi", upi);

    } else {
      throw invalidCredentials();
    }

    ConfirmPaymentRequest confirmation;

    try {
      confirmation = objectMapper.convertValue(body, ConfirmPaymentRequest.class);
    } catch (RuntimeException exception) {

      LOGGER.debug("Invoice credential conversion failed: errorType={}", exception.getClass().getSimpleName());

      throw invalidCredentials();
    }

    validate(confirmation);

    return confirmation;
  }

  // Ensure the idempotency key matches the invoice ID.
  private void validateKey(UUID invoiceId, String key) {
    if (invoiceId == null || !invoiceId.toString().equals(key)) {
      throw new PaymentException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY",
          "Idempotency key must match the invoice ID");
    }
  }

  // Validate requests without exposing sensitive values.
  private void validate(Object request) {
    if (!validator.validate(request).isEmpty()) {
      throw new PaymentException(HttpStatus.BAD_REQUEST, "INVALID_PAYMENT_REQUEST", "Invalid payment request");
    }
  }

  private PaymentException invalidCredentials() {
    return new PaymentException(HttpStatus.BAD_REQUEST, "INVALID_PAYMENT_CREDENTIALS",
        "Invalid payment credentials");
  }
}