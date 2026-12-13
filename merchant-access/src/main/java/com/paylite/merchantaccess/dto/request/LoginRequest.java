package com.paylite.merchantaccess.dto.request;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.paylite.merchantaccess.validation.BcryptLength;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import static com.paylite.merchantaccess.validation.EmailNormalization.normalizeEmail;

public record LoginRequest(
        @NotBlank @Email @Size(max = 254) @Pattern(regexp = "[^\\p{Cntrl}]+")
        @JsonDeserialize(using = StrictStringDeserializer.class)
        String email,
        @NotBlank @BcryptLength
        @JsonDeserialize(using = StrictStringDeserializer.class)
        @Schema(format = "password", accessMode = Schema.AccessMode.WRITE_ONLY)
        String password
) {
    public LoginRequest {
        email = normalizeEmail(email);
    }

    @Override
    public String toString() {
        return "LoginRequest[REDACTED]";
    }
}
