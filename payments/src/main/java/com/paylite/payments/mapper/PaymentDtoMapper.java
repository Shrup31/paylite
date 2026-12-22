package com.paylite.payments.mapper;

import com.paylite.payments.dto.CancelPaymentResponse;
import com.paylite.payments.dto.CardPaymentRequest;
import com.paylite.payments.dto.ConfirmPaymentRequest;
import com.paylite.payments.dto.ConfirmPaymentResponse;
import com.paylite.payments.dto.CreatePaymentRequest;
import com.paylite.payments.dto.CreatePaymentResponse;
import com.paylite.payments.dto.InvoiceInitiateRequest;
import com.paylite.payments.dto.InvoicePaymentRequest;
import com.paylite.payments.dto.InvoicePaymentResponse;
import com.paylite.payments.dto.PageResponse;
import com.paylite.payments.dto.PaymentHistoryResponse;
import com.paylite.payments.dto.RefundHistoryResponse;
import com.paylite.payments.dto.RefundRequest;
import com.paylite.payments.dto.RefundResponse;
import com.paylite.payments.dto.UpiPaymentRequest;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.entity.Refund;
import com.paylite.payments.exception.PaymentException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;
import org.springframework.http.HttpStatus;

@Mapper(componentModel = "spring", uses = MappedRequestValidator.class, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface PaymentDtoMapper {

  CreatePaymentRequest toCreateRequest(com.paylite.payments.generated.dto.CreatePaymentRequest source);

  ConfirmPaymentRequest toConfirmRequest(com.paylite.payments.generated.dto.ConfirmPaymentRequest source);

  CardPaymentRequest toCardRequest(com.paylite.payments.generated.dto.CardPaymentRequest source);

  UpiPaymentRequest toUpiRequest(com.paylite.payments.generated.dto.UpiPaymentRequest source);

  RefundRequest toRefundRequest(com.paylite.payments.generated.dto.RefundRequest source);

  com.paylite.payments.generated.dto.CreatePaymentResponse toCreateResponse(CreatePaymentResponse source);

  com.paylite.payments.generated.dto.ConfirmPaymentResponse toConfirmResponse(ConfirmPaymentResponse source);

  com.paylite.payments.generated.dto.CancelPaymentResponse toCancelResponse(CancelPaymentResponse source);

  com.paylite.payments.generated.dto.PaymentHistoryResponse toHistoryResponse(PaymentHistoryResponse source);

  com.paylite.payments.generated.dto.PaymentHistoryPage toHistoryPage(PageResponse<PaymentHistoryResponse> source);

  com.paylite.payments.generated.dto.RefundResponse toRefundResponse(RefundResponse source);

  @Mapping(target = "refundId", source = "id")
  @Mapping(target = "paymentId", source = "payment.id")
  RefundHistoryResponse toRefundHistoryDto(Refund source);

  List<RefundHistoryResponse> toRefundHistoryDtos(List<Refund> source);

  com.paylite.payments.generated.dto.RefundHistoryResponse toRefundHistoryResponse(RefundHistoryResponse source);

  List<com.paylite.payments.generated.dto.RefundHistoryResponse> toRefundHistoryResponses(
      List<RefundHistoryResponse> source);

  InvoiceInitiateRequest toInvoiceInitiateRequest(com.paylite.payments.generated.dto.InvoiceInitiateRequest source);

  @Mapping(target = "upiId", ignore = true)
  InvoicePaymentRequest toInvoiceCardRequest(com.paylite.payments.generated.dto.InvoicePaymentRequestOneOf source);

  @Mapping(target = "cardNumber", ignore = true)
  @Mapping(target = "expiryMonth", ignore = true)
  @Mapping(target = "expiryYear", ignore = true)
  @Mapping(target = "cvv", ignore = true)
  InvoicePaymentRequest toInvoiceUpiRequest(com.paylite.payments.generated.dto.InvoicePaymentRequestOneOf1 source);

  com.paylite.payments.generated.dto.InvoicePaymentResponse toInvoicePaymentResponse(InvoicePaymentResponse source);

  // Selects the appropriate invoice credential mapping.
  default InvoicePaymentRequest toInvoicePaymentRequest(
      com.paylite.payments.generated.dto.InvoicePaymentRequest source) {
    if (source instanceof com.paylite.payments.generated.dto.InvoicePaymentRequestOneOf card) {
      return toInvoiceCardRequest(card);
    }

    if (source instanceof com.paylite.payments.generated.dto.InvoicePaymentRequestOneOf1 upi) {
      return toInvoiceUpiRequest(upi);
    }

    throw new PaymentException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Invalid invoice payment credentials.");
  }

  PaymentStatus toDomainStatus(com.paylite.payments.generated.dto.PaymentStatus source);

  com.paylite.payments.generated.dto.PaymentStatus toGeneratedStatus(PaymentStatus source);

  // Converts API timestamps to domain timestamps.
  default Instant toInstant(OffsetDateTime source) {
    return source == null ? null : source.toInstant();
  }

  // Returns response timestamps in UTC.
  default OffsetDateTime toOffsetDateTime(Instant source) {
    return source == null ? null : source.atOffset(ZoneOffset.UTC);
  }
}