package com.paylite.payments.controller;

import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.generated.api.PaymentsApi;
import com.paylite.payments.generated.dto.CancelPaymentResponse;
import com.paylite.payments.generated.dto.ConfirmPaymentRequest;
import com.paylite.payments.generated.dto.ConfirmPaymentResponse;
import com.paylite.payments.generated.dto.CreatePaymentRequest;
import com.paylite.payments.generated.dto.CreatePaymentResponse;
import com.paylite.payments.generated.dto.PaymentHistoryPage;
import com.paylite.payments.generated.dto.PaymentHistoryResponse;
import com.paylite.payments.generated.dto.PaymentStatus;
import com.paylite.payments.generated.dto.RefundHistoryResponse;
import com.paylite.payments.generated.dto.RefundRequest;
import com.paylite.payments.generated.dto.RefundResponse;
import com.paylite.payments.mapper.PaymentDtoMapper;
import com.paylite.payments.service.PaymentCancellationService;
import com.paylite.payments.service.PaymentConfirmationService;
import com.paylite.payments.service.PaymentHistoryService;
import com.paylite.payments.service.PaymentRefundService;
import com.paylite.payments.service.PaymentService;
import com.paylite.security.context.MerchantContext;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@RestController
public class PaymentController implements PaymentsApi {

  private static final Logger LOGGER = LoggerFactory.getLogger(PaymentController.class);

  private final PaymentService paymentService;
  private final PaymentConfirmationService paymentConfirmationService;
  private final PaymentCancellationService paymentCancellationService;
  private final PaymentHistoryService paymentHistoryService;
  private final PaymentRefundService paymentRefundService;
  private final MerchantContext merchantContext;
  private final PaymentDtoMapper paymentDtoMapper;

  /**
   * Initializes the dependencies required for merchant payment endpoints.
   */
  public PaymentController(PaymentService paymentService, PaymentConfirmationService paymentConfirmationService,
      PaymentCancellationService paymentCancellationService,
      PaymentHistoryService paymentHistoryService, PaymentRefundService paymentRefundService,
      MerchantContext merchantContext, PaymentDtoMapper paymentDtoMapper) {
    this.paymentService = paymentService;
    this.paymentConfirmationService = paymentConfirmationService;
    this.paymentCancellationService = paymentCancellationService;
    this.paymentHistoryService = paymentHistoryService;
    this.paymentRefundService = paymentRefundService;
    this.merchantContext = merchantContext;
    this.paymentDtoMapper = paymentDtoMapper;
  }

  @Override
  public ResponseEntity<CreatePaymentResponse> createPayment(String idempotencyKey,
      CreatePaymentRequest createPaymentRequest,
      String xCorrelationId) {
    UUID merchantId = merchantContext.getMerchantId();

    LOGGER.debug("Create payment request received: merchantId={}", merchantId);

    var request = paymentDtoMapper.toCreateRequest(createPaymentRequest);

    var response = paymentService.createPayment(merchantId, request, idempotencyKey);

    var responseBody = paymentDtoMapper.toCreateResponse(response);

    LOGGER.debug("Create payment response prepared: paymentId={}, httpStatus=201", response.getPaymentId());

    return ResponseEntity.status(HttpStatus.CREATED).body(responseBody);
  }

  @Override
  public ResponseEntity<ConfirmPaymentResponse> confirmPayment(UUID paymentId, String idempotencyKey,
      ConfirmPaymentRequest confirmPaymentRequest,
      String xCorrelationId) {
    UUID merchantId = merchantContext.getMerchantId();

    LOGGER.debug("Confirm payment request received: merchantId={}, paymentId={}", merchantId, paymentId);

    var request = paymentDtoMapper.toConfirmRequest(confirmPaymentRequest);

    var response = paymentConfirmationService.confirmPayment(merchantId, paymentId, request, idempotencyKey);

    var responseBody = paymentDtoMapper.toConfirmResponse(response);

    LOGGER.debug("Confirm payment response prepared: paymentId={}, httpStatus=200", paymentId);

    return ResponseEntity.ok(responseBody);
  }

  @Override
  public ResponseEntity<CancelPaymentResponse> cancelPayment(UUID paymentId, String xCorrelationId) {
    UUID merchantId = merchantContext.getMerchantId();

    LOGGER.debug("Cancel payment request received: merchantId={}, paymentId={}", merchantId, paymentId);

    var response = paymentCancellationService.cancelPayment(merchantId, paymentId);

    var responseBody = paymentDtoMapper.toCancelResponse(response);

    LOGGER.info("Payment cancellation completed: merchantId={}, paymentId={}", merchantId, paymentId);

    LOGGER.debug("Cancel payment response prepared: paymentId={}, httpStatus=200", paymentId);

    return ResponseEntity.ok(responseBody);
  }

  @Override
  public ResponseEntity<PaymentHistoryResponse> getPayment(UUID paymentId, String xCorrelationId) {
    UUID merchantId = merchantContext.getMerchantId();

    LOGGER.debug("Get payment request received: merchantId={}, paymentId={}", merchantId, paymentId);

    var response = paymentHistoryService.getPayment(merchantId, paymentId);

    var responseBody = paymentDtoMapper.toHistoryResponse(response);

    LOGGER.debug("Get payment response prepared: paymentId={}, httpStatus=200", paymentId);

    return ResponseEntity.ok(responseBody);
  }

  @Override
  public ResponseEntity<List<RefundHistoryResponse>> getPaymentRefunds(UUID paymentId, String xCorrelationId) {
    UUID merchantId = merchantContext.getMerchantId();

    LOGGER.debug("Get payment refunds request received: merchantId={}, paymentId={}", merchantId, paymentId);

    var response = paymentHistoryService.getPaymentRefunds(merchantId, paymentId);

    var responseBody = paymentDtoMapper.toRefundHistoryResponses(response);

    LOGGER.debug("Get payment refunds response prepared: paymentId={}, refundCount={}, httpStatus=200",
        paymentId, responseBody.size());

    return ResponseEntity.ok(responseBody);
  }

  @Override
  public ResponseEntity<PaymentHistoryPage> getPaymentHistory(String xCorrelationId, PaymentStatus status,
      OffsetDateTime fromDate, OffsetDateTime toDate,
      BigDecimal minAmount, BigDecimal maxAmount,
      Integer page, Integer size, String sort, String sortBy,
      String sortDirection) {
    UUID merchantId = merchantContext.getMerchantId();

    LOGGER.debug("Payment history request received: merchantId={}, page={}, size={}", merchantId, page, size);

    ServletRequestAttributes attributes =
        (ServletRequestAttributes) RequestContextHolder.currentRequestAttributes();

    HttpServletRequest request = attributes.getRequest();

    String[] sortValues = request.getParameterValues("sort");

    if (sortValues != null && sortValues.length > 1) {
      throw new PaymentException(HttpStatus.BAD_REQUEST, "INVALID_FILTER", "Only one sort parameter is allowed.");
    }

    // Canonical sorting takes precedence over legacy parameters.
    if (sort != null) {
      String[] parts = sort.split(",", -1);

      if (parts.length != 2) {
        throw new PaymentException(HttpStatus.BAD_REQUEST, "INVALID_FILTER",
            "Sort must use field,direction format.");
      }

      sortBy = parts[0];
      sortDirection = parts[1];
    }

    var response = paymentHistoryService.getPaymentHistory(merchantId, paymentDtoMapper.toDomainStatus(status),
        paymentDtoMapper.toInstant(fromDate), paymentDtoMapper.toInstant(toDate), minAmount, maxAmount, page,
        size, sortBy, sortDirection);

    var responseBody = paymentDtoMapper.toHistoryPage(response);

    LOGGER.debug("Payment history response prepared: merchantId={}, httpStatus=200", merchantId);

    return ResponseEntity.ok(responseBody);
  }

  @Override
  public ResponseEntity<RefundResponse> refundPayment(UUID paymentId, String idempotencyKey,
      RefundRequest refundRequest, String xCorrelationId) {
    UUID merchantId = merchantContext.getMerchantId();

    LOGGER.debug("Refund payment request received: merchantId={}, paymentId={}", merchantId, paymentId);

    var request = paymentDtoMapper.toRefundRequest(refundRequest);

    var response = paymentRefundService.refundPayment(merchantId, paymentId, request, idempotencyKey);

    var responseBody = paymentDtoMapper.toRefundResponse(response);

    LOGGER.debug("Refund payment response prepared: paymentId={}, httpStatus=200", paymentId);

    return ResponseEntity.ok(responseBody);
  }
}