package com.paylite.payments.repository;

import java.util.UUID;
import java.math.BigDecimal;
import com.paylite.payments.entity.Refund;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RefundRepository extends JpaRepository<Refund, UUID> {

    // Calculate the total amount already refunded.
    @Query("""
            SELECT COALESCE(SUM(r.amount), 0)
            FROM Refund r
            WHERE r.payment.id = :paymentId
            """)
    BigDecimal sumRefundedAmount(@Param("paymentId") UUID paymentId);
}