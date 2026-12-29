package com.paylite.merchantaccess.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "refresh_tokens")
public class RefreshToken {

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  @Column(name = "id", nullable = false, updatable = false)
  private UUID id;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "user_id", nullable = false,
      updatable = false)
  private User user;

  @Column(name = "session_id",
      nullable = false, updatable = false)
  private UUID sessionId;

  @Column(name = "token_hash",
      nullable = false, unique = true,
      length = 64, updatable = false)
  private String tokenHash;

  @Column(name = "issued_at",
      nullable = false, updatable = false)
  private Instant issuedAt;

  @Column(name = "expires_at",
      nullable = false, updatable = false)
  private Instant expiresAt;

  @Column(name = "last_activity_at", nullable = false)
  private Instant lastActivityAt;

  @Column(name = "revoked_at")
  private Instant revokedAt;


  // Required by JPA
  protected RefreshToken() {
  }


  public RefreshToken(
      User user,
      UUID sessionId,
      String tokenHash,
      Instant issuedAt,
      Instant expiresAt
  ) {

    if (!expiresAt.isAfter(issuedAt)) {

      throw new IllegalArgumentException(
          "Token expiry must be after issuance"
      );
    }

    this.user = user;
    this.sessionId = sessionId;
    this.tokenHash = tokenHash;
    this.issuedAt = issuedAt;
    this.lastActivityAt = issuedAt;
    this.expiresAt = expiresAt;

    this.revokedAt = null;
  }


  public Instant getLastActivityAt() {
    return lastActivityAt;
  }

  public void recordActivity(Instant now) {
    if (now.isBefore(lastActivityAt) || !isUsable(now)) {
      throw new IllegalArgumentException("Session is not active");
    }
    lastActivityAt = now;
  }

  // A passive reload must not extend the idle deadline when credentials rotate.
  public void inheritActivity(RefreshToken previous) {
    if (!sessionId.equals(previous.sessionId) || previous.lastActivityAt.isAfter(issuedAt)) {
      throw new IllegalArgumentException("Invalid session predecessor");
    }
    lastActivityAt = previous.lastActivityAt;
  }

  // Check token expiry
  public boolean isExpired(Instant now) {

    return !expiresAt.isAfter(now);
  }


  // Check token revocation
  public boolean isRevoked() {

    return revokedAt != null;
  }


  // Check whether the token itself is usable
  public boolean isUsable(Instant now) {

    return !isExpired(now) && !isRevoked();
  }


  // Revoke token
  public void revoke(Instant now) {

    if (revokedAt == null) {

      if (now.isBefore(issuedAt)) {
        throw new IllegalArgumentException(
            "Revocation cannot precede issuance"
        );
      }

      revokedAt = now;
    }
  }

  // Getters

  public UUID getId() {
    return id;
  }

  public User getUser() {
    return user;
  }

  public UUID getSessionId() {
    return sessionId;
  }

  public String getTokenHash() {
    return tokenHash;
  }

  public Instant getIssuedAt() {
    return issuedAt;
  }

  public Instant getExpiresAt() {
    return expiresAt;
  }

  public Instant getRevokedAt() {
    return revokedAt;
  }
}