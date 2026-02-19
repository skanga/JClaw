package com.jclaw.bus;

/**
 * Raised when a message cannot be published due to queue saturation,
 * lifecycle state, interruption, or invalid input.
 */
public final class MessagePublishException extends IllegalStateException {
    private final String direction;
    private final PublishFailureReason reason;

    public MessagePublishException(
        String direction,
        PublishFailureReason reason,
        String message,
        Throwable cause
    ) {
        super(message, cause);
        this.direction = normalizeDirection(direction);
        this.reason = reason == null ? PublishFailureReason.INVALID_MESSAGE : reason;
    }

    public MessagePublishException(String direction, PublishFailureReason reason, String message) {
        this(direction, reason, message, null);
    }

    public String direction() {
        return direction;
    }

    public PublishFailureReason reason() {
        return reason;
    }

    private static String normalizeDirection(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }
}
