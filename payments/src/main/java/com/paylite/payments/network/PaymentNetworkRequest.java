package com.paylite.payments.network;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

public final class PaymentNetworkRequest
{
    private final UUID paymentId;
    private final BigDecimal amount;
    private final String currency;
    private final String method;
    private final CardCredentials card;
    private final UpiCredentials upi;
    //Other class cannot make the obj of this method
    private PaymentNetworkRequest(
            UUID paymentId,
            BigDecimal amount,
            String currency,
            String method,
            CardCredentials card,
            UpiCredentials upi)
    {
        this.paymentId = paymentId;
        this.amount = amount;
        this.currency = currency;
        this.method = method;
        this.card = card;
        this.upi = upi;
    }

    //Creates a card authorization request, that belongs to the class
    public static PaymentNetworkRequest forCard(
            UUID paymentId,
            BigDecimal amount,
            String currency,
            CardCredentials card
            )
    {
        return new PaymentNetworkRequest(
                paymentId,
                amount,
                currency,
                "CARD",
                //ensures the card is not null
                Objects.requireNonNull(card),
                //upi=null
                null
        );
    }

    //Creates a UPI authorization request, belonging to the class
    public static PaymentNetworkRequest forUpi(
            UUID paymentId,
            BigDecimal amount,
            String currency,
            UpiCredentials upi)
    {
        return new PaymentNetworkRequest(
                paymentId,
                amount,
                currency,
                "UPI",
                //Card=null
                null,
                //Ensures upi is not null
                Objects.requireNonNull(upi)
        );
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public String getMethod() {
        return method;
    }

    public CardCredentials getCard() {
        return card;
    }

    public UpiCredentials getUpi() {
        return upi;
    }
}
