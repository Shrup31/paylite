package com.paylite.payments.network;

public enum PaymentNetworkResult {
    //Network successfully authorized the payment.
    SUCCESS,

    INSUFFICIENT_FUNDS,
    //Network rejected the payment.
    DECLINED,
    //Simulated network did not respond in time.
    TIMEOUT
}
