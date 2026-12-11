package com.paylite.payments.network;

public final class CardCredentials {
    //holds data temporarily for payment authorization
    private final String number;
    private final int expiryMonth;
    private final int expiryYear;
    private final String cvv;

    public CardCredentials(String number, int expiryMonth, int expiryYear, String cvv) {
        this.number = number;
        this.expiryMonth = expiryMonth;
        this.expiryYear = expiryYear;
        this.cvv = cvv;
    }

    public String getNumber() {
        return number;
    }

    public int getExpiryMonth() {
        return expiryMonth;
    }

    public int getExpiryYear() {
        return expiryYear;
    }

    public String getCvv() {
        return cvv;
    }
}
