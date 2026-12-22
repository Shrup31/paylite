package com.paylite.merchantaccess.entity;

import com.paylite.merchantaccess.enums.MerchantStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "merchants")
public class Merchant {

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @Column(name = "name", nullable = false, length = 150)
  private String name;

  @Column(name = "email", nullable = false,
      unique = true, length = 254)
  private String email;

  @Enumerated(EnumType.STRING)
  @JdbcTypeCode(SqlTypes.VARCHAR)
  @Column(name = "status", nullable = false, length = 20)
  private MerchantStatus status;

  @Column(name = "created_at",
      nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;


  // Required by JPA
  protected Merchant() {
  }


  // Constructor for merchant registration
  public Merchant(String name, String email, Instant now) {

    this.name = name;
    this.email = email;
    this.status = MerchantStatus.PENDING;

    this.createdAt = now;
    this.updatedAt = now;
  }


  public void changeStatus(
      MerchantStatus newStatus,
      Instant now
  ) {
    MerchantState state = state();
    MerchantStatus next = switch (Objects.requireNonNull(newStatus, "newStatus")) {
      case ACTIVE -> state.activate();
      case REJECTED -> state.reject();
      case SUSPENDED -> state.suspend();
      case PENDING -> throw state.invalidTransition(newStatus);
    };
    apply(next, now);
  }

  public void approve(Instant now) {
    apply(state().approve(), now);
  }

  public void reactivate(Instant now) {
    apply(state().reactivate(), now);
  }

  private MerchantState state() {
    return MerchantState.valueOf(status.name());
  }

  private void apply(MerchantStatus next, Instant now) {
    Objects.requireNonNull(now, "now");
    status = next;
    updatedAt = now;
  }

  // Getters

  public UUID getId() {
    return id;
  }

  public String getName() {
    return name;
  }

  public String getEmail() {
    return email;
  }

  public MerchantStatus getStatus() {
    return status;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getUpdatedAt() {
    return updatedAt;
  }
}
