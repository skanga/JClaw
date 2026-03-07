package com.jclaw.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditLoggerTest {
    private static final ObjectMapper MAPPER = JsonMappers.json();

    @Test
    void writesOneEntryPerToolCall(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve(".jclaw/tool-audit.jsonl");
        AuditLogger logger = new AuditLogger(path, 128, Clock.systemUTC(), 5_000_000L);

        logger.log("session-a", "read_file", "call-1", Map.of("path", "file1.txt"), 10, true, null);
        logger.log("session-a", "write_file", "call-2", Map.of("path", "file2.txt"), 15, false, "permission denied");

        List<String> lines = Files.readAllLines(path);
        assertEquals(2, lines.size());

        JsonNode first = MAPPER.readTree(lines.get(0));
        JsonNode second = MAPPER.readTree(lines.get(1));
        assertTrue(first.path("entry_id").isTextual());
        assertTrue(first.path("hash").isTextual());
        assertTrue(first.path("previous_hash").isTextual());
        assertEquals("session-a", first.path("session_key").asText());
        assertEquals("call-1", first.path("call_id").asText());
        assertEquals("read_file", first.path("tool").asText());
        assertEquals(10, first.path("duration_ms").asInt());
        assertTrue(first.path("success").asBoolean());
        assertTrue(first.path("timestamp").isTextual());

        assertEquals("session-a", second.path("session_key").asText());
        assertEquals("call-2", second.path("call_id").asText());
        assertEquals("write_file", second.path("tool").asText());
        assertEquals(15, second.path("duration_ms").asInt());
        assertEquals(false, second.path("success").asBoolean());
        assertEquals("permission denied", second.path("error").asText());
        assertEquals(first.path("hash").asText(), second.path("previous_hash").asText());
    }

    @Test
    void redactsSensitiveArgumentsAndTruncatesLargeStrings() throws Exception {
        Path path = Files.createTempFile("audit", ".jsonl");
        try {
            AuditLogger logger = new AuditLogger(
                path,
                10,
                Clock.fixed(Instant.parse("2026-02-20T00:00:00Z"), ZoneOffset.UTC),
                5_000_000L
            );

            String longValue = "x".repeat(25);
            logger.log(
                "session-b",
                "write_file",
                "call-xyz",
                Map.of(
                    "path", "./safe.txt",
                    "api_key", "super-secret",
                    "token", "abc",
                    "password", "topsecret",
                    "secret", "super-secret",
                    "credential", "super-secret",
                    "authorization", "Bearer deadbeef",
                    "bearer", "abcd",
                    "payload", Map.of(
                        "ApiKey", "nested-secret",
                        "credential", "nested-credential",
                        "authorization", "Bearer nested-token",
                        "notes", longValue
                    )
                ),
                7,
                true,
                null
            );

            JsonNode record = MAPPER.readTree(Files.readAllLines(path).getFirst());
            JsonNode arguments = record.path("arguments");
            assertEquals("[REDACTED]", arguments.path("api_key").asText());
            assertEquals("[REDACTED]", arguments.path("token").asText());
            assertEquals("[REDACTED]", arguments.path("password").asText());
            assertEquals("[REDACTED]", arguments.path("secret").asText());
            assertEquals("[REDACTED]", arguments.path("credential").asText());
            assertEquals("[REDACTED]", arguments.path("authorization").asText());
            assertEquals("[REDACTED]", arguments.path("bearer").asText());
            assertEquals("[REDACTED]", arguments.path("payload").path("ApiKey").asText());
            assertEquals("[REDACTED]", arguments.path("payload").path("credential").asText());
            assertEquals("[REDACTED]", arguments.path("payload").path("authorization").asText());
            assertEquals("xxxxxxxxxx...", arguments.path("payload").path("notes").asText());
            assertEquals(4, arguments.path("payload").size());
            assertTrue(record.path("timestamp").isTextual());
        } finally {
            Files.deleteIfExists(path);
        }
    }

    @Test
    void usesClockForTimestamp() throws Exception {
        Path path = Files.createTempFile("audit-fixed", ".jsonl");
        try {
            Clock fixed = Clock.fixed(Instant.parse("2026-02-20T10:11:12Z"), ZoneOffset.UTC);
            AuditLogger logger = new AuditLogger(path, 50, fixed, 5_000_000L);
            logger.log("session-c", "message", "call-fixed", Map.of(), 1, true, null);

            JsonNode record = MAPPER.readTree(Files.readAllLines(path).getFirst());
            assertEquals("2026-02-20T10:11:12Z", record.path("timestamp").asText());
        } finally {
            Files.deleteIfExists(path);
        }
    }

    @Test
    void writesActiveSkillWhenProvided(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve("audit.jsonl");
        AuditLogger logger = new AuditLogger(path, 50, Clock.systemUTC(), 5_000_000L);

        logger.log("session-skill", "exec", "call-skill", Map.of("command", "echo hi"), 3, true, null, "tool_success", "ops");

        JsonNode record = MAPPER.readTree(Files.readAllLines(path).getFirst());
        assertEquals("ops", record.path("active_skill").asText());
    }

    @Test
    void rotatesWhenMaxBytesExceeded(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve("audit.jsonl");
        long maxBytes = 1000; // small to force rotation quickly but larger than a single line
        AuditLogger logger = new AuditLogger(path, 50, Clock.systemUTC(), maxBytes);

        // Write enough lines to exceed the cap
        for (int i = 0; i < 10; i++) {
            logger.log("s", "t", "c" + i, Map.of("n", i), 1, true, null);
        }

        Path backup = Path.of(path.toString() + ".1");
        assertTrue(Files.exists(path));
        assertTrue(Files.exists(backup));

        long currentSize = Files.size(path);
        long backupSize = Files.size(backup);
        assertTrue(currentSize < maxBytes);
        assertTrue(backupSize < maxBytes);

        // New write should target current log, not backup
        logger.log("s", "t", "final", Map.of(), 1, true, null);
        List<String> lines = Files.readAllLines(path);
        assertTrue(lines.stream().anyMatch(l -> l.contains("final")));

        // Ensure backup is older than current
        assertTrue(Files.getLastModifiedTime(backup).toMillis() <= Files.getLastModifiedTime(path).toMillis());
    }
}
