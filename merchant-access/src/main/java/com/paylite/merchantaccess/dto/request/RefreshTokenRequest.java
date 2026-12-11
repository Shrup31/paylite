package com.paylite.merchantaccess.dto.request;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RefreshTokenRequest(
        @NotBlank @Size(max = 256) @Schema(accessMode = Schema.AccessMode.WRITE_ONLY)
        @JsonDeserialize(using = StrictStringDeserializer.class)
        String refreshToken
) {
    @Override
    public String toString() {
        return "RefreshTokenRequest[REDACTED]";
    }
}
