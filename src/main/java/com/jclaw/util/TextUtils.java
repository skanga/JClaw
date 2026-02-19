package com.jclaw.util;

public final class TextUtils {
    private TextUtils() {
    }

    public static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    public static String asString(Object value) {
        return value == null ? null : value.toString();
    }
}
