package com.jclaw.util;

public final class ProviderErrors {
    private ProviderErrors() {
    }

    public static boolean isErrorStopReason(String stopReason) {
        return stopReason != null && "error".equalsIgnoreCase(stopReason.strip());
    }

    public static String normalizeProviderError(String content) {
        if (content == null || content.isBlank()) {
            return "provider returned an unspecified error";
        }

        String normalized = content.strip();
        if (normalized.regionMatches(true, 0, "error:", 0, 6)) {
            normalized = normalized.substring(6).strip();
        }

        return normalized.isEmpty() ? "provider returned an unspecified error" : normalized;
    }

    public static String formatProviderFailureMessage(String detail) {
        return "LLM call failed: " + normalizeProviderError(detail);
    }

    public static String formatCancellationMessage(String detail) {
        if (detail == null || detail.isBlank()) {
            return "Request cancelled.";
        }
        return "Request cancelled: " + detail;
    }

    public static final class ProviderCallFailedException extends RuntimeException {
        public ProviderCallFailedException(String message) {
            super(message == null || message.isBlank() ? "provider call failed" : message);
        }
    }
}
