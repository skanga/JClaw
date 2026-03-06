package com.jclaw.util;

import java.util.UUID;

public final class RequestIds {
    private RequestIds() {}

    public static String newId() {
        return UUID.randomUUID().toString();
    }

    public static String coerce(String candidate) {
        if (candidate == null) {
            return newId();
        }
        String trimmed = candidate.trim();
        if (trimmed.isEmpty()) {
            return newId();
        }
        return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
    }
}
