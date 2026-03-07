package com.jclaw.util;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/**
 * Audit event for a single tool execution.
 */
public record AuditRecord(
    @JsonProperty("entry_id") String entryId,
    @JsonProperty("previous_hash") String previousHash,
    String hash,
    @JsonProperty("event_type") String eventType,
    @JsonProperty("active_skill") String activeSkill,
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
        if (entryId == null) {
            entryId = "";
        }
        if (previousHash == null) {
            previousHash = "";
        }
        if (hash == null) {
            hash = "";
        }
        if (eventType == null) {
            eventType = "";
        }
        if (activeSkill == null) {
            activeSkill = "";
        }
        if (arguments == null) {
            arguments = Map.of();
        }
    }

    public AuditRecord(
        String entryId,
        String previousHash,
        String hash,
        String activeSkill,
        String sessionKey,
        String tool,
        String callId,
        long durationMs,
        boolean success,
        String error,
        String timestamp,
        Map<String, Object> arguments
    ) {
        this(entryId, previousHash, hash, "", activeSkill, sessionKey, tool, callId, durationMs, success, error, timestamp, arguments);
    }

    public AuditRecord(
        String entryId,
        String previousHash,
        String hash,
        String sessionKey,
        String tool,
        String callId,
        long durationMs,
        boolean success,
        String error,
        String timestamp,
        Map<String, Object> arguments
    ) {
        this(entryId, previousHash, hash, "", "", sessionKey, tool, callId, durationMs, success, error, timestamp, arguments);
    }
}
