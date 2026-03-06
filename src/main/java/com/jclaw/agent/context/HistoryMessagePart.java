package com.jclaw.agent.context;

import com.jclaw.session.Message;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * A historical message from the session (user, assistant, or tool role).
 * Trust decays over time — recent messages are more reliable than stale ones.
 * <p>
 * The trust score is captured once at construction via {@link #of(Message)},
 * making it deterministic for the lifetime of the part. The content() implementation
 * delegates to message.content() to avoid drift between the wrapped message and the
 * ContextPart view.
 */
public record HistoryMessagePart(Message message, double cachedTrust) implements ContextPart {
    public HistoryMessagePart {
        Objects.requireNonNull(message, "message must not be null");
        if (cachedTrust < 0.0 || cachedTrust > 1.0) {
            throw new IllegalArgumentException("cachedTrust must be in [0.0, 1.0] but was " + cachedTrust);
        }
    }

    /**
     * Creates a {@code HistoryMessagePart} with trust computed from the message's age at this instant.
     * Use this factory in production code to capture a deterministic trust snapshot.
     */
    public static HistoryMessagePart of(Message message) {
        Objects.requireNonNull(message, "message must not be null");
        Instant timestamp = message.timestamp();
        double trust;
        if (timestamp == null) {
            trust = 0.85;
        } else {
            long hoursOld = Math.max(0, Duration.between(timestamp, Instant.now()).toHours());
            trust = Math.max(0.5, 0.85 - (hoursOld * 0.01));
        }
        return new HistoryMessagePart(message, trust);
    }

    @Override
    public String provenance() { return "session_history:" + message.role(); }

    @Override
    public double trust() { return cachedTrust; }

    @Override
    public String content() { return message.content() != null ? message.content() : ""; }

    @Override
    public String category() { return "history"; }
}
