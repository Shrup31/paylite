package com.paylite.merchantaccess.dto.request;

import static com.paylite.merchantaccess.validation.EmailNormalization.normalizeEmail;
import static com.paylite.merchantaccess.validation.RegistrationFields.EMAIL_MAX_LENGTH;
import static com.paylite.merchantaccess.validation.RegistrationFields.NAME_MAX_LENGTH;
import static com.paylite.merchantaccess.validation.RegistrationFields.NO_CONTROL_CHARACTERS;
import static com.paylite.merchantaccess.validation.RegistrationFields.normalizeName;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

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

  public void setFullName(String fullName) {
    this.fullName = normalizeName(fullName);
  }

  public String getEmail() {
    return email;
  }

  public void setEmail(String email) {
    this.email = normalizeEmail(email);
  }

  public String getRole() {
    return role;
  }

  public void setRole(String role) {
    this.role = role;
  }
}
