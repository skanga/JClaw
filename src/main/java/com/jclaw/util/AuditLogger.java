package com.jclaw.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardCopyOption;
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
        AuditRecord record = new AuditRecord(
            sessionKey,
            tool,
            callId,
            durationMs,
            success,
            error,
            Instant.now(clock).toString(),
            sanitizeArguments(arguments)
        );
        writeLine(record);
    }

    private synchronized void writeLine(AuditRecord record) {
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            String line = MAPPER.writeValueAsString(record) + System.lineSeparator();
            rotateIfNeeded(line.length());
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

    private void rotateIfNeeded(long incomingLength) throws IOException {
        if (maxBytes <= 0) {
            return;
        }
        long currentSize = Files.exists(path) ? Files.size(path) : 0L;
        if (currentSize > 0 && currentSize + incomingLength > maxBytes) {
            Path backup = Path.of(path.toString() + ".1");
            try {
                Files.deleteIfExists(backup);
                Files.move(path, backup, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                log.warn("Failed to rotate audit log {}", path, e);
            }
        }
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
}
