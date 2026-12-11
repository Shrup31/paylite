package com.paylite.merchantaccess.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.Locale;

public record MerchantRegistrationRequest(

        @NotBlank(
                message = "Merchant name is required"
        )
        @Size(
                max = 150,
                message = "Merchant name cannot exceed 150 characters"
        )
        @Pattern(
                regexp = "[^\\p{Cntrl}]+",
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
                max = 254,
                message = "Merchant email cannot exceed 254 characters"
        )
        @Pattern(
                regexp = "[^\\p{Cntrl}]+",
                message = "Merchant email contains invalid characters"
        )
        String merchantEmail,


        @NotBlank(
                message = "Admin name is required"
        )
        @Size(
                max = 150,
                message = "Admin name cannot exceed 150 characters"
        )
        @Pattern(
                regexp = "[^\\p{Cntrl}]+",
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
                max = 254,
                message = "Admin email cannot exceed 254 characters"
        )
        @Pattern(
                regexp = "[^\\p{Cntrl}]+",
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

        merchantName = trim(merchantName);

        merchantEmail = normalizeEmail(merchantEmail);

        adminName = trim(adminName);

        adminEmail = normalizeEmail(adminEmail);

        // Never modify the password.
    }


    private static String trim(String value) {

        return value == null

                ? null

                : value.strip();
    }


    private static String normalizeEmail(String email) {

        return email == null

                ? null

                : email.strip()
                .toLowerCase(Locale.ROOT);
    }


    // Prevent accidental exposure of passwords and
    // personal information through record toString().
    @Override
    public String toString() {

        return "MerchantRegistrationRequest[REDACTED]";
    }
}