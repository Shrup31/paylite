package com.paylite.payments.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import com.fasterxml.jackson.annotation.JsonIgnore;

public class ConfirmPaymentRequest {

    // Enables nested validation of card credentials.
    @Valid
    private CardPaymentRequest card;

    // Enables nested validation of UPI credentials.
    @Valid
    private UpiPaymentRequest upi;

    public CardPaymentRequest getCard() {
        return card;
    }

    public UpiPaymentRequest getUpi() {
        return upi;
    }

    /**
     * Ensures exactly one payment method is provided.
     */
    @JsonIgnore
    @AssertTrue(message = "Provide either card or UPI details")
    public boolean isExactlyOneMethodProvided() {
        //XOR used
        return (card != null) ^ (upi != null);
    }

    public void setCard(CardPaymentRequest card) {
        this.card = card;
    }

    public void setUpi(UpiPaymentRequest upi) {
        this.upi = upi;
    }
}