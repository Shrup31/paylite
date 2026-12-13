package com.paylite.merchantaccess.validation;

import java.util.Locale;

public final class EmailNormalization {

    private EmailNormalization() {
    }

    public static String normalizeEmail(String email) {
        return email == null ? null : email.strip().toLowerCase(Locale.ROOT);
    }
}
