package com.paylite.merchantaccess.dto.response;

import com.paylite.merchantaccess.enums.MerchantStatus;

import java.time.Instant;
import java.util.UUID;

public record MerchantRegistrationResponse(

        UUID merchantId,

        UUID adminUserId,

        String merchantName,

        String merchantEmail,

        MerchantStatus status,

        Instant createdAt

) {
}