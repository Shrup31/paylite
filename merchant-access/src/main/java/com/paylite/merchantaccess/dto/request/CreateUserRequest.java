package com.paylite.merchantaccess.dto.request;

import static com.paylite.merchantaccess.validation.EmailNormalization.normalizeEmail;
import static com.paylite.merchantaccess.validation.RegistrationFields.EMAIL_MAX_LENGTH;
import static com.paylite.merchantaccess.validation.RegistrationFields.NAME_MAX_LENGTH;
import static com.paylite.merchantaccess.validation.RegistrationFields.NO_CONTROL_CHARACTERS;
import static com.paylite.merchantaccess.validation.RegistrationFields.normalizeName;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateUserRequest(
    @NotBlank @Size(max = NAME_MAX_LENGTH) @Pattern(regexp = NO_CONTROL_CHARACTERS)
    String fullName,

    @NotBlank @Email @Size(max = EMAIL_MAX_LENGTH) @Pattern(regexp = NO_CONTROL_CHARACTERS)
    String email,

    @NotBlank
    String password,

    @NotBlank
    String role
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
