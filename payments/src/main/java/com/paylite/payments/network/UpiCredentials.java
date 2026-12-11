package com.paylite.payments.network;

public final class UpiCredentials {
    private final String upiId;

    public UpiCredentials(String upiId) {
        this.upiId = upiId;
    }

    public String getUpiId() {
        return upiId;
    }
}
