package com.paylite.merchantaccess.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import static com.paylite.merchantaccess.validation.EmailNormalization.normalizeEmail;
import static com.paylite.merchantaccess.validation.RegistrationFields.*;

public record MerchantRegistrationRequest(

        @NotBlank(
                message = "Merchant name is required"
        )
        @Size(
                max = NAME_MAX_LENGTH,
                message = "Merchant name cannot exceed 150 characters"
        )
        @Pattern(
                regexp = NO_CONTROL_CHARACTERS,
                message = "Merchant name contains invalid characters"
        )
        String merchantName,


        @NotBlank(
                message = "Merchant email is required"
        )
        @Email(
                message = "Invalid merchant email address"
        )
        @Size(
                max = EMAIL_MAX_LENGTH,
                message = "Merchant email cannot exceed 254 characters"
        )
        @Pattern(
                regexp = NO_CONTROL_CHARACTERS,
                message = "Merchant email contains invalid characters"
        )
        String merchantEmail,


        @NotBlank(
                message = "Admin name is required"
        )
        @Size(
                max = NAME_MAX_LENGTH,
                message = "Admin name cannot exceed 150 characters"
        )
        @Pattern(
                regexp = NO_CONTROL_CHARACTERS,
                message = "Admin name contains invalid characters"
        )
        String adminName,


        @NotBlank(
                message = "Admin email is required"
        )
        @Email(
                message = "Invalid admin email address"
        )
        @Size(
                max = EMAIL_MAX_LENGTH,
                message = "Admin email cannot exceed 254 characters"
        )
        @Pattern(
                regexp = NO_CONTROL_CHARACTERS,
                message = "Admin email contains invalid characters"
        )
        String adminEmail,


        @NotBlank(
                message = "Password is required"
        )
        String password

) {

    // Compact record constructor
    public MerchantRegistrationRequest {

        merchantName = normalizeName(merchantName);

        merchantEmail = normalizeEmail(merchantEmail);

        adminName = normalizeName(adminName);

        adminEmail = normalizeEmail(adminEmail);

        // Never modify the password.
    }


    // Prevent accidental exposure of passwords and
    // personal information through record toString().
    @Override
    public String toString() {

        return "MerchantRegistrationRequest[REDACTED]";
    }
}
