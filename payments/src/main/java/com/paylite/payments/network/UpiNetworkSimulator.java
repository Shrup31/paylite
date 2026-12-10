package com.paylite.payments.network;

import org.springframework.stereotype.Component;

import java.util.Map;

@Component
public class UpiNetworkSimulator implements PaymentNetwork{
    //Fixed Upi IDs
    private static final Map<String, PaymentNetworkResult> TEST_UPI_IDS= Map.of(
            "success@bank", PaymentNetworkResult.SUCCESS,
            "faliure@bank", PaymentNetworkResult.DECLINED
    );
    @Override
    public String getSupportedMethod(){
        return "UPI";
    }
    @Override
    public PaymentNetworkResult authorize(PaymentNetworkRequest request){
        String upiId=request.getUpi().getUpiId();

        // Decline UPI IDs that are not configured in the simulator.
        return TEST_UPI_IDS.getOrDefault(
                upiId,
                PaymentNetworkResult.DECLINED
        );
    }
}
