package com.paylite.payments.service;

import com.paylite.payments.dto.CreatePaymentRequest;
import com.paylite.payments.dto.CreatePaymentResponse;
import com.paylite.payments.entity.IdempotencyOperation;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.repository.PaymentRepository;
import com.paylite.payments.util.RequestFingerprint;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PaymentService {

  private static final Logger LOGGER = LoggerFactory.getLogger(PaymentService.class);

  private final PaymentRepository paymentRepository;
  private final IdempotencyService idempotencyService;
  private final TransactionTemplate transactionTemplate;

  /**
   * Initializes payment dependencies and transaction management.
   */
  public PaymentService(PaymentRepository paymentRepository, IdempotencyService idempotencyService,
      PlatformTransactionManager transactionManager) {
    this.paymentRepository = paymentRepository;
    this.idempotencyService = idempotencyService;

    this.transactionTemplate = new TransactionTemplate(transactionManager);
    this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * Initiates a payment and safely handles concurrent requests.
   */
  public CreatePaymentResponse createPayment(UUID merchantId, CreatePaymentRequest request, String idempotencyKey) {
    LOGGER.debug("Payment initiation requested: merchantId={}", merchantId);

    String fingerprint = RequestFingerprint.forInitiation(request);

    try {
      CreatePaymentResponse response = transactionTemplate.execute(status ->
          initiatePayment(merchantId, request, idempotencyKey, fingerprint));

      LOGGER.info("Payment initiation completed: merchantId={}, paymentId={}", merchantId, response.getPaymentId());

      return response;

    } catch (PaymentException exception) {

      if (!"IDEMPOTENCY_CONFLICT".equals(exception.getCode())) {
        throw exception;
      }

      LOGGER.debug("Recovering from initiation idempotency conflict: merchantId={}", merchantId);

      // Retrieve the winning response after rollback.
      CreatePaymentResponse response = transactionTemplate.execute(status ->
          findExistingResponse(merchantId, idempotencyKey, fingerprint).orElseThrow(() -> exception));

      LOGGER.debug("Concurrent payment response recovered: merchantId={}, paymentId={}", merchantId, response.getPaymentId());

      return response;
    }
  }

  // Create the payment and idempotency record atomically.
  private CreatePaymentResponse initiatePayment(UUID merchantId, CreatePaymentRequest request, String idempotencyKey,
      String fingerprint) {
    Optional<CreatePaymentResponse> existingResponse = findExistingResponse(merchantId, idempotencyKey,
        fingerprint);

    if (existingResponse.isPresent()) {
      LOGGER.debug("Replaying existing payment initiation response: merchantId={}, paymentId={}",
          merchantId, existingResponse.get().getPaymentId());

      return existingResponse.get();
    }

    Payment payment = new Payment();

    payment.setMerchantId(merchantId);
    payment.setAmount(request.getAmount());
    payment.setCurrency(request.getCurrency());
    payment.setMethod(request.getMethod());
    payment.setMerchantReference(request.getMerchantReference());

    payment.setStatus(PaymentStatus.CREATED);
    payment.setFee(BigDecimal.ZERO.setScale(2));

    Payment savedPayment = paymentRepository.saveAndFlush(payment);

    CreatePaymentResponse response = toResponse(savedPayment);

    // Store the original response in the same transaction.
    idempotencyService.saveResponse(idempotencyKey, IdempotencyOperation.INITIATE, savedPayment, fingerprint,
        response, 201);

    return response;
  }

  // Retrieve a completed response within the merchant's scope.
  private Optional<CreatePaymentResponse> findExistingResponse(UUID merchantId, String idempotencyKey,
      String fingerprint) {
    return idempotencyService.findExistingResponse(merchantId, idempotencyKey, IdempotencyOperation.INITIATE,
        fingerprint, CreatePaymentResponse.class);
  }

  // Convert the payment entity into its response DTO.
  private CreatePaymentResponse toResponse(Payment payment) {
    CreatePaymentResponse response = new CreatePaymentResponse();

    response.setPaymentId(payment.getId());
    response.setAmount(payment.getAmount());
    response.setCurrency(payment.getCurrency());
    response.setMethod(payment.getMethod());
    response.setMerchantReference(payment.getMerchantReference());
    response.setStatus(payment.getStatus());
    response.setCreatedAt(payment.getCreatedAt());

    return response;
  }
}