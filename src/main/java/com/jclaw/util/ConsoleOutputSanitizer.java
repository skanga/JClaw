package com.jclaw.util;

/**
 * Normalizes user-visible terminal text to avoid encoding artifacts.
 */
public final class ConsoleOutputSanitizer {
    private static final int DEFAULT_MAX_LENGTH = 4000;
    private static final int DEFAULT_ASSISTANT_SUMMARY_MAX_LENGTH = 4000;
    private static final String TRUNCATED_SUFFIX = "...";

    private ConsoleOutputSanitizer() {}

    public static String sanitize(String value) {
        return sanitize(value, DEFAULT_MAX_LENGTH);
    }

    public static String sanitizeForAssistantSummary(String value) {
        return sanitize(value, DEFAULT_ASSISTANT_SUMMARY_MAX_LENGTH);
    }

    public static String sanitize(String value, int maxLength) {
        String normalized = normalizePunctuation(value);
        String cleaned = stripControlCharacters(normalized);
        return truncate(cleaned, maxLength);
    }

    private static String normalizePunctuation(String value) {
        if (value == null) {
            return "";
        }

        return value
            .replace("\u00E2\u20AC\u0153", "\"")
            .replace("\u00E2\u20AC\u009D", "\"")
            .replace("\u00E2\u20AC\u02DC", "'")
            .replace("\u00E2\u20AC\u2122", "'")
            .replace('\u201C', '"')
            .replace('\u201D', '"')
            .replace('\u201E', '"')
            .replace('\u201F', '"')
            .replace('\u2018', '\'')
            .replace('\u2019', '\'')
            .replace('\u201A', '\'')
            .replace('\uFFFD', '"');
    }

    private static String stripControlCharacters(String value) {
        if (value == null || value.isEmpty()) {
            return value == null ? "" : value;
        }

        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            int width = Character.charCount(cp);
            i += width;

            if (cp == '\n' || cp == '\r' || cp == '\t' || !Character.isISOControl(cp)) {
                out.appendCodePoint(cp);
            }
        }

        return out.toString();
    }

    private static String truncate(String value, int maxLength) {
        if (maxLength <= 0) {
            return "";
        }

        if (value == null || value.length() <= maxLength) {
            return value;
        }

        if (maxLength <= TRUNCATED_SUFFIX.length()) {
            return TRUNCATED_SUFFIX.substring(0, maxLength);
        }

        return value.substring(0, maxLength - TRUNCATED_SUFFIX.length()) + TRUNCATED_SUFFIX;
    }
}
