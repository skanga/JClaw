package com.jclaw.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class AuditRecordTest {
    @Test
    void argumentsDefaultToEmptyMap() {
        AuditRecord record = new AuditRecord(
            "entry-1",
            "",
            "",
            "",
            "session-1",
            "read_file",
            "call-1",
            12,
            true,
            null,
            "2026-02-20T00:00:00Z",
            null
        );

        assertNotNull(record.arguments());
        assertEquals(0, record.arguments().size());
    }

    @Test
    void canDeserializeExpectedAuditFields() throws JsonProcessingException {
        String json = """
            {
              "entry_id": "entry-1",
              "previous_hash": "",
              "hash": "abc123",
              "session_key": "session-1",
              "tool": "write_file",
              "call_id": "call-2",
              "duration_ms": 33,
              "success": false,
              "error": "permission denied",
              "timestamp": "2026-02-20T12:34:56Z",
              "arguments": {
                "path": "secrets.txt"
              }
            }
            """;

        JsonNode node = JsonMappers.json().readTree(json);
        AuditRecord record = JsonMappers.json().treeToValue(node, AuditRecord.class);

        assertEquals("entry-1", record.entryId());
        assertEquals("", record.previousHash());
        assertEquals("abc123", record.hash());
        assertEquals("", record.activeSkill());
        assertEquals("session-1", record.sessionKey());
        assertEquals("write_file", record.tool());
        assertEquals("call-2", record.callId());
        assertEquals(33, record.durationMs());
        assertEquals(false, record.success());
        assertEquals("permission denied", record.error());
        assertEquals("2026-02-20T12:34:56Z", record.timestamp());
        assertEquals("secrets.txt", record.arguments().get("path"));
    }
}
