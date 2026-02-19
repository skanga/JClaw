package com.jclaw.bus;

/**
 * Structured reasons for message bus publish failures.
 */
public enum PublishFailureReason {
    INVALID_MESSAGE,
    QUEUE_FULL,
    BUS_CLOSED,
    INTERRUPTED,
    MARKER_PUBLISH_FAILED;
}
