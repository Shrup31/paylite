package com.paylite.payments.network;
//Common Contract for payment network implementations
public interface PaymentNetwork {
    //Returns the payment method supported by this network
    String getSupportedMethod();

    //Authorizes a payment and returns network outcome.
    PaymentNetworkResult authorize(
            PaymentNetworkRequest request
    );
}
