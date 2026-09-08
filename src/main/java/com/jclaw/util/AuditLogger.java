package com.jclaw.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Writes one JSONL audit event per tool execution.
 */
public class AuditLogger {
    private static final Logger log = LoggerFactory.getLogger(AuditLogger.class);
    public static final int DEFAULT_MAX_ARGUMENT_LENGTH = 200;
    private static final long DEFAULT_MAX_BYTES = 5_000_000L;
    private static final String REDACTED_VALUE = "[REDACTED]";
    private static final String TRUNCATED_SUFFIX = "...";
    private static final Set<String> SENSITIVE_KEYS = Set.of(
        "apikey",
        "token",
        "password",
        "secret",
        "credential",
        "authorization",
        "bearer"
    );
    private static final ObjectMapper MAPPER = JsonMappers.json();

    private final Path path;
    private final int maxArgumentLength;
    private final Clock clock;
    private final long maxBytes;

    public AuditLogger(Path path) {
        this(path, DEFAULT_MAX_ARGUMENT_LENGTH, Clock.systemUTC(), DEFAULT_MAX_BYTES);
    }

    public AuditLogger(Path path, int maxArgumentLength) {
        this(path, maxArgumentLength, Clock.systemUTC(), DEFAULT_MAX_BYTES);
    }

    public AuditLogger(Path path, int maxArgumentLength, Clock clock, long maxBytes) {
        if (path == null) {
            throw new IllegalArgumentException("audit path is required");
        }
        if (maxArgumentLength <= 0) {
            throw new IllegalArgumentException("maxArgumentLength must be > 0");
        }
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be > 0");
        }
        this.path = path;
        this.maxArgumentLength = maxArgumentLength;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.maxBytes = maxBytes;
    }

    public void log(
        String sessionKey,
        String tool,
        String callId,
        Map<String, Object> arguments,
        long durationMs,
        boolean success,
        String error
    ) {
        writeLine(sessionKey, tool, callId, arguments, durationMs, success, error, inferEventType(success, error), null);
    }

    public void log(
        String sessionKey,
        String tool,
        String callId,
        Map<String, Object> arguments,
        long durationMs,
        boolean success,
        String error,
        String eventType
    ) {
        writeLine(sessionKey, tool, callId, arguments, durationMs, success, error, eventType, null);
    }

    public void log(
        String sessionKey,
        String tool,
        String callId,
        Map<String, Object> arguments,
        long durationMs,
        boolean success,
        String error,
        String eventType,
        String activeSkill
    ) {
        writeLine(sessionKey, tool, callId, arguments, durationMs, success, error, eventType, activeSkill);
    }

    private synchronized void writeLine(
        String sessionKey,
        String tool,
        String callId,
        Map<String, Object> arguments,
        long durationMs,
        boolean success,
        String error,
        String eventType,
        String activeSkill
    ) {
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            String previousHash = readLastHash();
            String timestamp = Instant.now(clock).toString();
            String entryId = timestamp + ":" + (callId == null ? "unknown" : callId);
            Map<String, Object> sanitizedArguments = sanitizeArguments(arguments);
            String effectiveEventType = eventType == null ? "" : eventType;
            String effectiveActiveSkill = activeSkill == null ? "" : activeSkill;
            String hash = computeHash(entryId, previousHash, effectiveEventType, effectiveActiveSkill, sessionKey, tool, callId, durationMs, success, error, timestamp, sanitizedArguments);
            AuditRecord record = new AuditRecord(
                entryId,
                previousHash,
                hash,
                effectiveEventType,
                effectiveActiveSkill,
                sessionKey,
                tool,
                callId,
                durationMs,
                success,
                error,
                timestamp,
                sanitizedArguments
            );
            String line = MAPPER.writeValueAsString(record) + System.lineSeparator();
            if (rotateIfNeeded(line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)) {
                // Each retained segment has an independently verifiable chain origin.
                previousHash = "";
                hash = computeHash(entryId, previousHash, effectiveEventType, effectiveActiveSkill, sessionKey, tool, callId, durationMs, success, error, timestamp, sanitizedArguments);
                record = new AuditRecord(entryId, previousHash, hash, effectiveEventType, effectiveActiveSkill,
                    sessionKey, tool, callId, durationMs, success, error, timestamp, sanitizedArguments);
                line = MAPPER.writeValueAsString(record) + System.lineSeparator();
            }
            Files.writeString(
                path,
                line,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.APPEND
            );
        } catch (IOException e) {
            // Best-effort: audit failures should never break tool execution.
            log.warn("Failed to write audit log {}: {}", path, e.getMessage());
        }
    }

    private String readLastHash() throws IOException {
        if (!Files.exists(path)) {
            return "";
        }
        List<String> lines = Files.readAllLines(path);
        if (lines.isEmpty()) {
            return "";
        }
        AuditRecord last = MAPPER.readValue(lines.getLast(), AuditRecord.class);
        return last.hash();
    }

    private boolean rotateIfNeeded(long incomingLength) throws IOException {
        if (maxBytes <= 0) {
            return false;
        }
        long currentSize = Files.exists(path) ? Files.size(path) : 0L;
        if (currentSize > 0 && currentSize + incomingLength > maxBytes) {
            Path backup = Path.of(path.toString() + ".1");
            try {
                Files.deleteIfExists(backup);
                Files.move(path, backup, StandardCopyOption.REPLACE_EXISTING);
                return true;
            } catch (IOException e) {
                log.warn("Failed to rotate audit log {}", path, e);
            }
        }
        return false;
    }

    private Map<String, Object> sanitizeArguments(Map<String, Object> arguments) {
        if (arguments == null || arguments.isEmpty()) {
            return Map.of();
        }

        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : arguments.entrySet()) {
            String key = entry.getKey();
            if (key == null) {
                continue;
            }
            String normalizedKey = normalizeKey(key);
            if (SENSITIVE_KEYS.contains(normalizedKey)) {
                sanitized.put(key, REDACTED_VALUE);
            } else {
                sanitized.put(key, sanitize(entry.getValue()));
            }
        }
        return sanitized;
    }

    @SuppressWarnings("unchecked")
    private Object sanitize(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> child = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                String normalized = normalizeKey(key);
                if (SENSITIVE_KEYS.contains(normalized)) {
                    child.put(key, REDACTED_VALUE);
                } else {
                    child.put(key, sanitize(entry.getValue()));
                }
            }
            return child;
        }
        if (value instanceof List<?> list) {
            List<Object> children = new ArrayList<>(list.size());
            for (Object item : list) {
                children.add(sanitize(item));
            }
            return children;
        }
        if (value instanceof Object[] array) {
            List<Object> children = new ArrayList<>(array.length);
            for (Object item : array) {
                children.add(sanitize(item));
            }
            return children;
        }
        if (value instanceof String text) {
            return truncate(text, maxArgumentLength);
        }
        return value;
    }

    private String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen) + TRUNCATED_SUFFIX;
    }

    private String normalizeKey(String key) {
        return key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private String computeHash(
        String entryId,
        String previousHash,
        String eventType,
        String activeSkill,
        String sessionKey,
        String tool,
        String callId,
        long durationMs,
        boolean success,
        String error,
        String timestamp,
        Map<String, Object> arguments
    ) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String canonical = String.join("|",
                safe(entryId),
                safe(previousHash),
                safe(eventType),
                safe(activeSkill),
                safe(sessionKey),
                safe(tool),
                safe(callId),
                Long.toString(durationMs),
                Boolean.toString(success),
                safe(error),
                safe(timestamp),
                MAPPER.writeValueAsString(arguments)
            );
            byte[] bytes = digest.digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IOException("failed to compute audit hash: " + e.getMessage(), e);
        }
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private String inferEventType(boolean success, String error) {
        if (success) {
            return "tool_success";
        }
        if (error == null) {
            return "tool_error";
        }
        String normalized = error.toLowerCase(Locale.ROOT);
        if (normalized.contains("policy")) {
            return "policy_denied";
        }
        if (normalized.contains("dry-run")) {
            return "dry_run";
        }
        if (normalized.contains("not found")) {
            return "tool_missing";
        }
        return "tool_error";
    }
}
