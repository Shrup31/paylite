package com.paylite.payments.specification;

import com.paylite.payments.entity.Payment;
import com.paylite.payments.entity.PaymentStatus;
import org.springframework.data.jpa.domain.Specification;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public class PaymentSpecification {

    private PaymentSpecification() {
    }

    // Restrict results to the authenticated merchant.
    public static Specification<Payment> belongsToMerchant(
            UUID merchantId
    ) {
        return (root, query, cb) ->
                cb.equal(root.get("merchantId"), merchantId);
    }

    // Filter payments by status.
    public static Specification<Payment> hasStatus(
            PaymentStatus status
    ) {
        return (root, query, cb) ->
                cb.equal(root.get("status"), status);
    }

    // Include payments created on or after the start date.
    public static Specification<Payment> createdFrom(
            Instant fromDate
    ) {
        return (root, query, cb) ->
                cb.greaterThanOrEqualTo(
                        root.<Instant>get("createdAt"),
                        fromDate
                );
    }

    // Include payments created on or before the end date.
    public static Specification<Payment> createdTo(
            Instant toDate
    ) {
        return (root, query, cb) ->
                cb.lessThanOrEqualTo(
                        root.<Instant>get("createdAt"),
                        toDate
                );
    }

    // Filter by minimum payment amount.
    public static Specification<Payment> minimumAmount(
            BigDecimal minAmount
    ) {
        return (root, query, cb) ->
                cb.greaterThanOrEqualTo(
                        root.<BigDecimal>get("amount"),
                        minAmount
                );
    }

    // Filter by maximum payment amount.
    public static Specification<Payment> maximumAmount(
            BigDecimal maxAmount
    ) {
        return (root, query, cb) ->
                cb.lessThanOrEqualTo(
                        root.<BigDecimal>get("amount"),
                        maxAmount
                );
    }
}