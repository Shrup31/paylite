package com.paylite.ledger.service;

import com.paylite.ledger.dto.Requests.ReverseRequest;
import com.paylite.ledger.enums.TransactionType;
import com.paylite.ledger.strategy.PostingTypes.PostingContext;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/** Deterministic v1 hash of all defined request fields, not the resulting journal entries. */
public final class RequestFingerprint {
    private RequestFingerprint() {}

    public static String posting(TransactionType type, PostingContext context) {
        return hash("paylite-ledger-v1", type.name(), name(context.merchantId()),
                name(context.currency()), decimal(context.amount()), decimal(context.fee()),
                decimal(context.net()), name(context.bank()), context.description());
    }

    public static String reversal(UUID originalId, ReverseRequest request) {
        return hash("paylite-ledger-v1", TransactionType.REVERSAL.name(), originalId.toString(), request.reason());
    }

    private static String decimal(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }

    private static String name(Object value) {
        return value == null ? null : value.toString();
    }

    private static String hash(String... fields) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(buffer)) {
                for (String field : fields) {
                    if (field == null) {
                        output.writeInt(-1); // null differs from empty string
                    } else {
                        byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
                        output.writeInt(bytes.length);
                        output.write(bytes);
                    }
                }
            }
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(buffer.toByteArray()));
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("Cannot compute request fingerprint", e);
        }
    }
}
