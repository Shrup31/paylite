package com.paylite.merchantaccess.entity;

import com.paylite.merchantaccess.enums.AuditEventType;
import com.paylite.merchantaccess.enums.AuditOutcome;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Immutable
@Table(name = "audit_events")
public class AuditEvent {

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @Enumerated(EnumType.STRING)
  @JdbcTypeCode(SqlTypes.VARCHAR)
  @Column(name = "event_type",
      nullable = false, length = 40)
  private AuditEventType eventType;

  @Column(name = "actor_user_id")
  private UUID actorUserId;

  @Column(name = "merchant_id")
  private UUID merchantId;

  @Column(name = "target_type", length = 30)
  private String targetType;

  @Column(name = "target_id")
  private UUID targetId;

  @Enumerated(EnumType.STRING)
  @JdbcTypeCode(SqlTypes.VARCHAR)
  @Column(name = "outcome",
      nullable = false, length = 10)
  private AuditOutcome outcome;

  @Column(name = "details", length = 1000)
  private String details;

  @Column(name = "correlation_id",
      nullable = false, length = 64)
  private String correlationId;

  @Column(name = "created_at",
      nullable = false, updatable = false)
  private Instant createdAt;


  // Required by JPA
  protected AuditEvent() {
  }


  public AuditEvent(
      AuditEventType eventType,
      UUID actorUserId,
      UUID merchantId,
      String targetType,
      UUID targetId,
      AuditOutcome outcome,
      String details,
      String correlationId,
      Instant createdAt
  ) {

    this.eventType = eventType;
    this.actorUserId = actorUserId;
    this.merchantId = merchantId;
    this.targetType = targetType;
    this.targetId = targetId;

    this.outcome = outcome;
    this.details = details;
    this.correlationId = correlationId;
    this.createdAt = createdAt;
  }

  // Getters

  public UUID getId() {
    return id;
  }

  public AuditEventType getEventType() {
    return eventType;
  }

  public UUID getActorUserId() {
    return actorUserId;
  }

  public UUID getMerchantId() {
    return merchantId;
  }

  public String getTargetType() {
    return targetType;
  }

  public UUID getTargetId() {
    return targetId;
  }

  public AuditOutcome getOutcome() {
    return outcome;
  }

  public String getDetails() {
    return details;
  }

  public String getCorrelationId() {
    return correlationId;
  }

  public Instant getCreatedAt() {
    return createdAt;
  }
}