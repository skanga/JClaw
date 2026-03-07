package com.jclaw.cli;

import com.jclaw.util.AuditLogger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditCommandTest {

    @Test
    void runVerifyPrintsSummary(@TempDir Path tempDir) throws Exception {
        Path auditPath = tempDir.resolve("audit.jsonl");
        AuditLogger logger = new AuditLogger(
            auditPath,
            50,
            Clock.fixed(Instant.parse("2026-03-06T00:00:00Z"), ZoneOffset.UTC),
            5_000_000L
        );
        logger.log("session-a", "read_file", "call-1", Map.of("path", "a.txt"), 10, true, null, "tool_success");
        logger.log("session-a", "exec", "call-2", Map.of("command", "echo hi"), 11, false, "Tool blocked by policy", "policy_denied");

        PrintStream previousOut = System.out;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(output));
            AuditCommand.run(new String[] {"audit", "verify", auditPath.toString()});
        } finally {
            System.setOut(previousOut);
        }

        String text = output.toString(StandardCharsets.UTF_8);
        assertTrue(text.contains("Audit log verified"));
        assertTrue(text.contains("Event types:"));
        assertTrue(text.contains("tool_success: 1"));
        assertTrue(text.contains("policy_denied: 1"));
        assertTrue(text.contains("Tools:"));
        assertTrue(text.contains("read_file: 1"));
        assertTrue(text.contains("exec: 1"));
    }

    @Test
    void runVerifyThrowsSecurityFailureWhenChainIsInvalid(@TempDir Path tempDir) throws Exception {
        Path auditPath = tempDir.resolve("audit.jsonl");
        AuditLogger logger = new AuditLogger(
            auditPath,
            50,
            Clock.fixed(Instant.parse("2026-03-06T00:00:00Z"), ZoneOffset.UTC),
            5_000_000L
        );
        logger.log("session-a", "read_file", "call-1", Map.of("path", "a.txt"), 10, true, null, "tool_success");
        String tampered = java.nio.file.Files.readString(auditPath).replace("\"tool\":\"read_file\"", "\"tool\":\"exec\"");
        java.nio.file.Files.writeString(auditPath, tampered);

        CliSecurityFailureException error = assertThrows(
            CliSecurityFailureException.class,
            () -> AuditCommand.run(new String[]{"audit", "verify", auditPath.toString()})
        );

        assertTrue(error.getMessage().contains("Audit log verification failed"));
    }
}
