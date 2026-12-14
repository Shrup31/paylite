package com.paylite.merchantaccess.dto.request;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import static com.paylite.merchantaccess.validation.EmailNormalization.normalizeEmail;
import static com.paylite.merchantaccess.validation.RegistrationFields.*;

public class UpdateUserRequest {

    @Size(max = NAME_MAX_LENGTH)
    @Pattern(regexp = NO_CONTROL_CHARACTERS)
    private String fullName;

    @Email
    @Size(max = EMAIL_MAX_LENGTH)
    @Pattern(regexp = NO_CONTROL_CHARACTERS)
    private String email;

    @Pattern(regexp = "[A-Z_]+")
    private String role;

    public String getFullName() {
        return fullName;
    }

    @JsonSetter(nulls = Nulls.FAIL)
    @JsonDeserialize(using = StrictStringDeserializer.class)
    public void setFullName(String fullName) {
        this.fullName = normalizeName(fullName);
    }

    public String getEmail() {
        return email;
    }

    @JsonSetter(nulls = Nulls.FAIL)
    @JsonDeserialize(using = StrictStringDeserializer.class)
    public void setEmail(String email) {
        this.email = normalizeEmail(email);
    }

    @Schema(allowableValues = {"MERCHANT_ADMIN", "MERCHANT_STAFF"})
    public String getRole() {
        return role;
    }

    @JsonSetter(nulls = Nulls.FAIL)
    @JsonDeserialize(using = StrictStringDeserializer.class)
    public void setRole(String role) {
        this.role = role;
    }
}
