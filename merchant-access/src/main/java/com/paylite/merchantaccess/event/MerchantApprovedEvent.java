package com.paylite.merchantaccess.event;

import java.util.UUID;

public record MerchantApprovedEvent(UUID merchantId, String merchantEmail, String correlationId) {

    @Override
    public String toString() {
        return "MerchantApprovedEvent[merchantId=" + merchantId + "]";
    }
}
