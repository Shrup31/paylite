package com.paylite.payments.util;

import com.paylite.payments.dto.CreatePaymentRequest;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Generates request fingerprints using non-sensitive data.
 */
public final class RequestFingerprint {

    private RequestFingerprint() {
        // Prevent instantiation of the utility class.
    }

    /**
     * Generates a fingerprint for payment initiation.
     */
    public static String forInitiation(
            CreatePaymentRequest request
    ) {
        return hash(
                normalizeAmount(request.getAmount()),
                request.getCurrency(),
                request.getMethod(),
                request.getMerchantReference()
        );
    }

    /**
     * Generates a fingerprint for payment confirmation.
     */
    public static String forConfirmation(UUID paymentId) {
        return hash(paymentId.toString());
    }

    /**
     * Generates a fingerprint for a refund request.
     */
    public static String forRefund(
            UUID paymentId,
            BigDecimal amount
    ) {
        return hash(
                paymentId.toString(),
                normalizeAmount(amount)
        );
    }

    /**
     * Ensures equivalent monetary values produce the same hash.
     */
    private static String normalizeAmount(BigDecimal amount) {
        return amount.stripTrailingZeros().toPlainString();
    }

    /**
     * Generates a SHA-256 hash from the supplied values.
     */
    private static String hash(String... values) {

        try {
            MessageDigest digest =
                    MessageDigest.getInstance("SHA-256");

            for (String value : values) {

                // Prefix each value with its length.
                String field = value == null
                        ? "-1:"
                        : value.length() + ":" + value;

                digest.update(
                        field.getBytes(StandardCharsets.UTF_8)
                );
            }

            return HexFormat.of().formatHex(digest.digest());

        } catch (NoSuchAlgorithmException exception) {

            throw new IllegalStateException(
                    "SHA-256 is unavailable.",
                    exception
            );
        }
    }
}