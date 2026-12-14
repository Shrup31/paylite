package com.paylite.merchantaccess.validation;

public final class RegistrationFields {

    public static final int NAME_MAX_LENGTH = 150;
    public static final int EMAIL_MAX_LENGTH = 254;
    public static final String NO_CONTROL_CHARACTERS = "[^\\p{Cntrl}]+";

    private RegistrationFields() {
    }

    public static String normalizeName(String value) {
        return value == null ? null : value.strip();
    }
}
