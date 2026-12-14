package com.paylite.payments.entity;

// Represents the processing state of an idempotent operation.
public enum IdempotencyStatus {
    PENDING,
    COMPLETED
}