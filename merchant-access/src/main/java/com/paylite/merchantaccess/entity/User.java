package com.paylite.merchantaccess.entity;

import com.paylite.merchantaccess.enums.RoleType;

import jakarta.persistence.*;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "users")
public class User {

    private static final int MAX_FAILED_ATTEMPTS = 5;

    private static final Duration LOCK_DURATION =
            Duration.ofMinutes(15);


    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "merchant_id")
    private Merchant merchant;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "role_id", nullable = false)
    private Role role;

    @Column(name = "email", nullable = false,
            unique = true, length = 254)
    private String email;

    @Column(name = "password_hash",
            nullable = false, length = 255)
    private String passwordHash;

    @Column(name = "full_name",
            nullable = false, length = 150)
    private String fullName;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "failed_login_count", nullable = false)
    private int failedLoginCount;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    @Column(name = "created_at",
            nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;


    // Required by JPA
    protected User() {
    }


    // Constructor for creating users
    public User(
            Merchant merchant,
            Role role,
            String email,
            String passwordHash,
            String fullName,
            Instant now
    ) {

        validateMerchantRole(merchant, role);

        this.merchant = merchant;
        this.role = role;
        this.email = email;
        this.passwordHash = passwordHash;
        this.fullName = fullName;

        this.enabled = true;
        this.failedLoginCount = 0;

        this.lockedUntil = null;
        this.lastLoginAt = null;

        this.createdAt = now;
        this.updatedAt = now;
    }


    // Verify merchant and role relationship
    private void validateMerchantRole(
            Merchant merchant,
            Role role
    ) {

        if (role == null) {
            throw new IllegalArgumentException(
                    "Role is required"
            );
        }

        if (role.getName() == RoleType.PLATFORM_ADMIN) {

            if (merchant != null) {
                throw new IllegalArgumentException(
                        "Platform admin cannot belong to a merchant"
                );
            }

        } else {

            if (merchant == null) {
                throw new IllegalArgumentException(
                        "Merchant user must belong to a merchant"
                );
            }
        }
    }


    // Check if the account is currently locked
    public boolean isLocked(Instant now) {

        return lockedUntil != null
                && lockedUntil.isAfter(now);
    }


    // Remove an expired account lock
    public void clearExpiredLock(Instant now) {

        if (lockedUntil != null
                && !lockedUntil.isAfter(now)) {

            lockedUntil = null;
            failedLoginCount = 0;
            updatedAt = now;
        }
    }


    // Record a wrong password attempt
    // Returns true if the account becomes locked
    public boolean recordFailedLogin(Instant now) {

        clearExpiredLock(now);

        if (!enabled || isLocked(now)) {
            return false;
        }

        failedLoginCount++;
        updatedAt = now;

        if (failedLoginCount >= MAX_FAILED_ATTEMPTS) {

            lockedUntil = now.plus(LOCK_DURATION);

            return true;
        }

        return false;
    }


    // Record successful login
    public void recordSuccessfulLogin(Instant now) {

        if (!enabled || isLocked(now)) {
            throw new IllegalStateException(
                    "User is not eligible for login"
            );
        }

        failedLoginCount = 0;
        lockedUntil = null;
        lastLoginAt = now;
        updatedAt = now;
    }


    // Disable user without deleting database record
    public void disable(Instant now) {

        if (enabled) {
            enabled = false;
            updatedAt = now;
        }
    }


    // Update user name
    public void changeFullName(
            String fullName,
            Instant now
    ) {
        this.fullName = fullName;
        this.updatedAt = now;
    }


    // Update login email
    public void changeEmail(
            String email,
            Instant now
    ) {
        this.email = email;
        this.updatedAt = now;
    }


    // Change user role
    public void changeRole(
            Role newRole,
            Instant now
    ) {
        validateMerchantRole(merchant, newRole);

        this.role = newRole;
        this.updatedAt = now;
    }


    // Getters

    public UUID getId() {
        return id;
    }

    public Merchant getMerchant() {
        return merchant;
    }

    public Role getRole() {
        return role;
    }

    public String getEmail() {
        return email;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public String getFullName() {
        return fullName;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public int getFailedLoginCount() {
        return failedLoginCount;
    }

    public Instant getLockedUntil() {
        return lockedUntil;
    }

    public Instant getLastLoginAt() {
        return lastLoginAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}