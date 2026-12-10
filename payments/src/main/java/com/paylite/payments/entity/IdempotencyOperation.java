package com.paylite.payments.entity;
//Identifies Operations requiring idempotency protection
public enum IdempotencyOperation {
    INITIATE,
    CONFIRM,
    REFUND
}
