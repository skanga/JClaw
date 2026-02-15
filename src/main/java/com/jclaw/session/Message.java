// src/main/java/com/jclaw/session/Message.java
package com.jclaw.session;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

public record Message(
    String role,
    String content,
    @JsonProperty("tool_calls") Object toolCalls,
    @JsonProperty("tool_call_id") String toolCallId,
    Instant timestamp
) {
    public Message(String role, String content) {
        this(role, content, null, null, Instant.now());
    }

    public Message(String role, String content, Object toolCalls, String toolCallId) {
        this(role, content, toolCalls, toolCallId, Instant.now());
    }
}
