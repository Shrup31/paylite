package com.paylite.payments.service;

import com.paylite.payments.dto.PageResponse;
import com.paylite.payments.dto.PaymentHistoryResponse;
import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import com.paylite.payments.exception.PaymentException;
import com.paylite.payments.repository.PaymentRepository;
import com.paylite.payments.specification.PaymentSpecification;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class PaymentHistoryService {

    private final PaymentRepository paymentRepository;

    public PaymentHistoryService(
            PaymentRepository paymentRepository
    ) {
        this.paymentRepository = paymentRepository;
    }

    // Retrieve details of a merchant-owned payment.
    public PaymentHistoryResponse getPayment(
            UUID merchantId,
            UUID paymentId
    ) {
        Payment payment = paymentRepository
                .findByIdAndMerchantId(paymentId, merchantId)
                .orElseThrow(() -> new PaymentException(
                        HttpStatus.NOT_FOUND,
                        "PAYMENT_NOT_FOUND",
                        "Payment not found."
                ));

        return toResponse(payment);
    }

    // Retrieve filtered and paginated payment history.
    public PageResponse<PaymentHistoryResponse> getPaymentHistory(
            UUID merchantId,
            PaymentStatus status,
            Instant fromDate,
            Instant toDate,
            BigDecimal minAmount,
            BigDecimal maxAmount,
            int page,
            int size,
            String sortBy,
            String sortDirection
    ) {

        validateFilters(
                fromDate, toDate,
                minAmount, maxAmount,
                page, size,
                sortBy, sortDirection
        );

        // Merchant ownership is always mandatory.
        Specification<Payment> specification =
                PaymentSpecification.belongsToMerchant(
                        merchantId
                );

        if (status != null) {
            specification = specification.and(
                    PaymentSpecification.hasStatus(status)
            );
        }

        if (fromDate != null) {
            specification = specification.and(
                    PaymentSpecification.createdFrom(fromDate)
            );
        }

        if (toDate != null) {
            specification = specification.and(
                    PaymentSpecification.createdTo(toDate)
            );
        }

        if (minAmount != null) {
            specification = specification.and(
                    PaymentSpecification.minimumAmount(minAmount)
            );
        }

        if (maxAmount != null) {
            specification = specification.and(
                    PaymentSpecification.maximumAmount(maxAmount)
            );
        }

        Sort.Direction direction =
                Sort.Direction.fromString(sortDirection);

        // Use payment ID as a stable secondary sorting field.
        Sort sort = Sort.by(direction, sortBy)
                .and(Sort.by(direction, "id"));

        Pageable pageable = PageRequest.of(
                page, size, sort
        );

        Page<PaymentHistoryResponse> result =
                paymentRepository
                        .findAll(specification, pageable)
                        .map(this::toResponse);

        return new PageResponse<>(
                result.getContent(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages(),
                result.isFirst(),
                result.isLast()
        );
    }

    // Validate filtering, pagination and sorting parameters.
    private void validateFilters(
            Instant fromDate,
            Instant toDate,
            BigDecimal minAmount,
            BigDecimal maxAmount,
            int page,
            int size,
            String sortBy,
            String sortDirection
    ) {

        if (page < 0) {
            throw invalidFilter(
                    "Page number cannot be negative."
            );
        }

        if (size < 1 || size > 100) {
            throw invalidFilter(
                    "Page size must be between 1 and 100."
            );
        }

        if (fromDate != null && toDate != null
                && fromDate.isAfter(toDate)) {

            throw invalidFilter(
                    "From date cannot be after to date."
            );
        }

        if (minAmount != null && minAmount.signum() < 0) {
            throw invalidFilter(
                    "Minimum amount cannot be negative."
            );
        }

        if (maxAmount != null && maxAmount.signum() < 0) {
            throw invalidFilter(
                    "Maximum amount cannot be negative."
            );
        }

        if (minAmount != null && maxAmount != null
                && minAmount.compareTo(maxAmount) > 0) {

            throw invalidFilter(
                    "Minimum amount cannot exceed maximum amount."
            );
        }

        if (!"createdAt".equals(sortBy)
                && !"amount".equals(sortBy)
                && !"status".equals(sortBy)) {

            throw invalidFilter(
                    "Sort field must be createdAt, amount or status."
            );
        }

        if (!"asc".equalsIgnoreCase(sortDirection)
                && !"desc".equalsIgnoreCase(sortDirection)) {

            throw invalidFilter(
                    "Sort direction must be asc or desc."
            );
        }
    }

    // Return a consistent error for invalid filters.
    private PaymentException invalidFilter(String message) {

        return new PaymentException(
                HttpStatus.BAD_REQUEST,
                "INVALID_FILTER",
                message
        );
    }

    // Convert the payment entity into the API response.
    private PaymentHistoryResponse toResponse(Payment payment) {

        return new PaymentHistoryResponse(
                payment.getId(),
                payment.getMerchantReference(),
                payment.getAmount(),
                payment.getCurrency(),
                payment.getMethod(),
                payment.getStatus(),
                payment.getFee(),
                payment.getCreatedAt()
        );
    }
}