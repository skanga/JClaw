package com.jclaw.util;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class AuditVerifier {
    private static final ObjectMapper MAPPER = JsonMappers.json();

    public VerificationSummary verify(Path path) throws IOException {
        if (path == null || !Files.exists(path)) {
            return new VerificationSummary(false, 0, List.of("audit log not found: " + path), Map.of(), Map.of());
        }

        List<String> errors = new ArrayList<>();
        List<String> lines = Files.readAllLines(path);
        String previousHash = "";
        int checked = 0;
        Map<String, Integer> eventCounts = new LinkedHashMap<>();
        Map<String, Integer> toolCounts = new LinkedHashMap<>();

        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            checked++;
            AuditRecord record = MAPPER.readValue(line, AuditRecord.class);
            if (!previousHash.equals(record.previousHash())) {
                errors.add("previous hash mismatch at entry " + record.entryId());
            }
            String expectedHash = computeHash(record);
            if (!expectedHash.equals(record.hash())) {
                errors.add("hash mismatch at entry " + record.entryId());
            }
            increment(eventCounts, record.eventType() == null || record.eventType().isBlank() ? "unknown" : record.eventType());
            increment(toolCounts, record.tool() == null || record.tool().isBlank() ? "unknown" : record.tool());
            previousHash = record.hash();
        }

        return new VerificationSummary(errors.isEmpty(), checked, List.copyOf(errors), Map.copyOf(eventCounts), Map.copyOf(toolCounts));
    }

    private String computeHash(AuditRecord record) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String canonical = String.join("|",
                safe(record.entryId()),
                safe(record.previousHash()),
                safe(record.eventType()),
                safe(record.activeSkill()),
                safe(record.sessionKey()),
                safe(record.tool()),
                safe(record.callId()),
                Long.toString(record.durationMs()),
                Boolean.toString(record.success()),
                safe(record.error()),
                safe(record.timestamp()),
                MAPPER.writeValueAsString(record.arguments())
            );
            byte[] bytes = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IOException("failed to verify audit hash: " + e.getMessage(), e);
        }
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private void increment(Map<String, Integer> counts, String key) {
        counts.merge(key, 1, Integer::sum);
    }

    public record VerificationSummary(
        boolean valid,
        int entriesChecked,
        List<String> errors,
        Map<String, Integer> eventTypes,
        Map<String, Integer> tools
    ) {}
}
