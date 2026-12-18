package com.paylite.merchantaccess.dto.response;

import com.paylite.merchantaccess.enums.RoleType;

import java.time.Instant;
import java.util.UUID;

public record UserView(UUID userId, UUID merchantId, String fullName, String email, RoleType role,
                       boolean enabled, Instant createdAt, Instant updatedAt) {

}
