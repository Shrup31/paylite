package com.paylite.merchantaccess.dto.response;

import com.paylite.merchantaccess.enums.MerchantStatus;

import java.time.Instant;
import java.util.UUID;

public record MerchantLifecycleResponse(UUID merchantId, MerchantStatus status, Instant updatedAt) {

}
