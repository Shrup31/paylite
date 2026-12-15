package com.paylite.merchantaccess.dto.request;

import com.paylite.merchantaccess.validation.BcryptLength;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import static com.paylite.merchantaccess.validation.EmailNormalization.normalizeEmail;

public record LoginRequest(
        @NotBlank @Email @Size(max = 254) @Pattern(regexp = "[^\\p{Cntrl}]+")
        String email,
        @NotBlank @BcryptLength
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
