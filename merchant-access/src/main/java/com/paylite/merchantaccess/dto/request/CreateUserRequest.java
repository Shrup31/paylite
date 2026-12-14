package com.paylite.merchantaccess.dto.request;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import static com.paylite.merchantaccess.validation.EmailNormalization.normalizeEmail;
import static com.paylite.merchantaccess.validation.RegistrationFields.*;

public record CreateUserRequest(
        @NotBlank @Size(max = NAME_MAX_LENGTH) @Pattern(regexp = NO_CONTROL_CHARACTERS)
        @JsonDeserialize(using = StrictStringDeserializer.class) String fullName,

        @NotBlank @Email @Size(max = EMAIL_MAX_LENGTH) @Pattern(regexp = NO_CONTROL_CHARACTERS)
        @JsonDeserialize(using = StrictStringDeserializer.class) String email,

        @NotBlank @Schema(accessMode = Schema.AccessMode.WRITE_ONLY, format = "password")
        @JsonDeserialize(using = StrictStringDeserializer.class) String password,

        @NotBlank @Schema(allowableValues = {"MERCHANT_ADMIN", "MERCHANT_STAFF"})
        @JsonDeserialize(using = StrictStringDeserializer.class) String role
) {

    public CreateUserRequest {
        fullName = normalizeName(fullName);
        email = normalizeEmail(email);
    }

    @Override
    public String toString() {
        return "CreateUserRequest[REDACTED]";
    }
}
