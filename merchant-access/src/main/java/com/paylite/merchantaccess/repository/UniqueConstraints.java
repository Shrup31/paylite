package com.paylite.merchantaccess.repository;

import java.sql.SQLException;
import java.util.Locale;

public final class UniqueConstraints {

    private UniqueConstraints() {
    }

    public static boolean isViolation(Throwable exception, String constraintName) {
        String constraint = constraintName.toLowerCase(Locale.ROOT);
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && "23505".equals(sql.getSQLState())
                    && sql.getMessage() != null && sql.getMessage().toLowerCase(Locale.ROOT).contains(constraint)) {
                return true;
            }
        }
        return false;
    }
}
