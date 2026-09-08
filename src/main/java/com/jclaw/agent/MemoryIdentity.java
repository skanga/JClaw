package com.jclaw.agent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

final class MemoryIdentity {
    private MemoryIdentity() {}

    static String id(String category, String content) {
        String c = category == null ? "general" : category.trim().toLowerCase(Locale.ROOT);
        String text = content == null ? "" : content.trim();
        String framed = c.length() + ":" + c + text.length() + ":" + text;
        try {
            return "v2-" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(framed.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 is required", e); }
    }
}
