package com.paylite.payments.network;

import org.springframework.stereotype.Component;

import java.util.Map;

//Test Cards
@Component
public class CardNetworkStimulator implements PaymentNetwork {
    //Fixed Test cards
    private static final Map<String, PaymentNetworkResult> TEST_CARDS=
            Map.of(
                    "4111111111111111", PaymentNetworkResult.SUCCESS,
                    "4000000000009995", PaymentNetworkResult.INSUFFICIENT_FUNDS,
                    "4000000000000002", PaymentNetworkResult.DECLINED,
                    "4000000000000119", PaymentNetworkResult.TIMEOUT
            );
    @Override
    public String getSupportedMethod(){
        return "CARD";
    }
    @Override
    public PaymentNetworkResult authorize(PaymentNetworkRequest request){
        String cardNumber=request.getCard().getNumber();

        //Deline cards which are not configured
        return TEST_CARDS.getOrDefault(
                cardNumber,
                PaymentNetworkResult.DECLINED
        );
    }
}
