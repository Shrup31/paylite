package com.paylite.payments.repository;

import com.paylite.payments.entity.Refund;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefundRepository extends JpaRepository<Refund, UUID> {

  // Calculate the total amount already refunded.
  @Query("""
      SELECT COALESCE(SUM(r.amount), 0)
      FROM Refund r
      WHERE r.payment.id = :paymentId
      """)
  BigDecimal sumRefundedAmount(@Param("paymentId") UUID paymentId);

  // Retrieve refunds in reverse chronological order.
  List<Refund> findByPaymentIdOrderByCreatedAtDescIdDesc(UUID paymentId);
}
