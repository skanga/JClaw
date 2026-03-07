package com.jclaw.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditVerifierTest {

    @Test
    void verifyPassesForUntamperedHashChain(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve("audit.jsonl");
        AuditLogger logger = new AuditLogger(path, 50, Clock.fixed(Instant.parse("2026-03-06T00:00:00Z"), ZoneOffset.UTC), 5_000_000L);
        logger.log("session-a", "read_file", "call-1", Map.of("path", "a.txt"), 10, true, null);
        logger.log("session-a", "write_file", "call-2", Map.of("path", "b.txt"), 11, false, "denied");

        AuditVerifier.VerificationSummary summary = new AuditVerifier().verify(path);

        assertTrue(summary.valid());
        assertEquals(2, summary.entriesChecked());
        assertEquals(1, summary.eventTypes().get("tool_success"));
        assertEquals(1, summary.eventTypes().get("tool_error"));
        assertEquals(1, summary.tools().get("read_file"));
    }

    @Test
    void verifyDetectsTamperedEntry(@TempDir Path tempDir) throws Exception {
        Path path = tempDir.resolve("audit.jsonl");
        AuditLogger logger = new AuditLogger(path, 50, Clock.fixed(Instant.parse("2026-03-06T00:00:00Z"), ZoneOffset.UTC), 5_000_000L);
        logger.log("session-a", "read_file", "call-1", Map.of("path", "a.txt"), 10, true, null);
        logger.log("session-a", "write_file", "call-2", Map.of("path", "b.txt"), 11, false, "denied");

        String tampered = Files.readString(path).replace("\"tool\":\"write_file\"", "\"tool\":\"exec\"");
        Files.writeString(path, tampered);

        AuditVerifier.VerificationSummary summary = new AuditVerifier().verify(path);

        assertFalse(summary.valid());
        assertTrue(summary.errors().stream().anyMatch(error -> error.toLowerCase().contains("hash")));
    }
}
