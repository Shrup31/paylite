package com.paylite.merchantaccess.entity;

import com.paylite.merchantaccess.enums.MerchantStatus;

import jakarta.persistence.*;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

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


    // Business method
    public void changeStatus(
            MerchantStatus newStatus,
            Instant now
    ) {
        this.status = newStatus;
        this.updatedAt = now;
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