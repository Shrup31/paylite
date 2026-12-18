package com.paylite.payments.controller;

import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.generated.api.InternalPaymentsApi;
import com.paylite.payments.generated.dto.CreatePaymentResponse;
import com.paylite.payments.generated.dto.InvoiceInitiateRequest;
import com.paylite.payments.generated.dto.InvoicePaymentRequest;
import com.paylite.payments.generated.dto.InvoicePaymentResponse;
import com.paylite.payments.mapper.PaymentDtoMapper;
import com.paylite.payments.service.InvoicePaymentService;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class InternalPaymentController implements InternalPaymentsApi {

  private static final Logger LOGGER = LoggerFactory.getLogger(InternalPaymentController.class);

  private final InvoicePaymentService invoicePaymentService;
  private final PaymentDtoMapper paymentDtoMapper;
  private final HttpServletRequest httpServletRequest;
  private final String internalToken;

  /**
   * Initializes the dependencies required for internal payment endpoints.
   */
  public InternalPaymentController(InvoicePaymentService invoicePaymentService, PaymentDtoMapper paymentDtoMapper,
      HttpServletRequest httpServletRequest,
      @Value("${paylite.internal.token:}") String internalToken) {
    this.invoicePaymentService = invoicePaymentService;
    this.paymentDtoMapper = paymentDtoMapper;
    this.httpServletRequest = httpServletRequest;
    this.internalToken = internalToken;
  }

  @Override
  public ResponseEntity<CreatePaymentResponse> initiateInvoicePayment(String idempotencyKey,
      InvoiceInitiateRequest invoiceInitiateRequest,
      String xCorrelationId) {
    validateToken();

    LOGGER.debug("Internal invoice initiation request received");

    var request = paymentDtoMapper.toInvoiceInitiateRequest(invoiceInitiateRequest);

    var response = invoicePaymentService.initiate(request, idempotencyKey);

    var responseBody = paymentDtoMapper.toCreateResponse(response);

    LOGGER.debug("Internal invoice initiation response prepared: paymentId={}, httpStatus=201", response.getPaymentId());

    return ResponseEntity.status(HttpStatus.CREATED).body(responseBody);
  }

  @Override
  public ResponseEntity<InvoicePaymentResponse> confirmInvoicePayment(UUID paymentId, String idempotencyKey,
      InvoicePaymentRequest invoicePaymentRequest,
      String xCorrelationId) {
    validateToken();

    LOGGER.debug("Internal invoice confirmation request received: paymentId={}", paymentId);

    var request = paymentDtoMapper.toInvoicePaymentRequest(invoicePaymentRequest);

    var response = invoicePaymentService.confirm(paymentId, request, idempotencyKey);

    var responseBody = paymentDtoMapper.toInvoicePaymentResponse(response);

    LOGGER.debug("Internal invoice confirmation response prepared: paymentId={}, httpStatus=200", paymentId);

    return ResponseEntity.ok(responseBody);
  }

  @Override
  public ResponseEntity<InvoicePaymentResponse> payInvoice(String idempotencyKey,
      InvoicePaymentRequest invoicePaymentRequest,
      String xCorrelationId) {
    validateToken();

    LOGGER.debug("Internal invoice payment request received");

    var request = paymentDtoMapper.toInvoicePaymentRequest(invoicePaymentRequest);

    var response = invoicePaymentService.pay(request, idempotencyKey);

    var responseBody = paymentDtoMapper.toInvoicePaymentResponse(response);

    LOGGER.debug("Internal invoice payment response prepared: httpStatus=200");

    return ResponseEntity.ok(responseBody);
  }

  // Rejects internal requests without a valid shared token.
  private void validateToken() {
    String token = httpServletRequest.getHeader("X-Internal-Token");

    if (internalToken.isBlank() || token == null
        || !MessageDigest.isEqual(internalToken.getBytes(StandardCharsets.UTF_8),
        token.getBytes(StandardCharsets.UTF_8))) {

      LOGGER.warn("Internal payment authentication rejected");

      throw new PaymentException(HttpStatus.UNAUTHORIZED, "INVALID_INTERNAL_TOKEN",
          "Invalid internal authentication");
    }
  }
}