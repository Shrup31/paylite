package com.paylite.merchantaccess.event;

import java.util.UUID;

public record MerchantRegisteredEvent(

        UUID merchantId,

        String adminEmail

) {

    @Override
    public String toString() {

        return "MerchantRegisteredEvent[merchantId="
                + merchantId
                + "]";
    }
}