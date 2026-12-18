package com.paylite.payments.entity;

import com.paylite.payments.network.PaymentNetworkResult;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

//Repreasents an individual payment authorization attempt.
@Entity
@Table(name = "payment_attempts")
public class PaymentAttempt {

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  private UUID id;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "payment_id", nullable = false)
  private Payment payment;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 30)
  private PaymentNetworkResult result;

  @Column(name = "card_last_four", length = 4)
  private String cardLastFour;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt;

  protected PaymentAttempt() {
    // Required by JPA.
  }

  public PaymentAttempt(Payment payment, PaymentNetworkResult result, String cardLastFour, Instant createdAt) {
    this.payment = payment;
    this.result = result;
    this.cardLastFour = cardLastFour;
    this.createdAt = createdAt;
  }

  public UUID getId() {
    return id;
  }

  public Payment getPayment() {
    return payment;
  }

  public PaymentNetworkResult getResult() {
    return result;
  }

  public String getCardLastFour() {
    return cardLastFour;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}