package com.jclaw.util;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/**
 * Audit event for a single tool execution.
 */
public record AuditRecord(
    @JsonProperty("session_key") String sessionKey,
    String tool,
    @JsonProperty("call_id") String callId,
    @JsonProperty("duration_ms") long durationMs,
    boolean success,
    String error,
    String timestamp,
    Map<String, Object> arguments
) {
    public AuditRecord {
        if (arguments == null) {
            arguments = Map.of();
        }
    }
}
