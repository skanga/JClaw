package com.jclaw.agent.context;

import com.jclaw.session.Message;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.*;

class ContextPartTest {

    // --- SystemIdentityPart ---

    @Test
    void systemIdentityPart_hasCorrectMetadata() {
        var part = new SystemIdentityPart("identity content");
        assertEquals("system_generated:identity", part.provenance());
        assertEquals(1.0, part.trust());
        assertEquals("system", part.category());
        assertEquals("identity content", part.content());
    }

    // --- BootstrapFilePart ---

    @Test
    void bootstrapFilePart_hasCorrectProvenance() {
        var part = new BootstrapFilePart("SOUL.md", "soul content", 0.85);
        assertEquals("bootstrap_file:SOUL.md", part.provenance());
        assertEquals(0.85, part.trust());
        assertEquals("bootstrap", part.category());
    }

    @Test
    void bootstrapFilePart_rejectsTrustOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> new BootstrapFilePart("X.md", "x", -0.1));
        assertThrows(IllegalArgumentException.class, () -> new BootstrapFilePart("X.md", "x", 1.01));
    }

    @Test
    void bootstrapFilePart_acceptsBoundaryTrustValues() {
        assertDoesNotThrow(() -> new BootstrapFilePart("X.md", "x", 0.0));
        assertDoesNotThrow(() -> new BootstrapFilePart("X.md", "x", 1.0));
    }

    // --- SkillsPart ---

    @Test
    void skillsPart_hasCorrectMetadata() {
        var part = new SkillsPart("skills content");
        assertEquals("skills_loader", part.provenance());
        assertEquals(0.9, part.trust());
        assertEquals("skills", part.category());
    }

    // --- MemoryPart ---

    @Test
    void memoryPart_hasCorrectProvenance() {
        var part = new MemoryPart("long_term", "memory content", 0.7);
        assertEquals("memory_store:long_term", part.provenance());
        assertEquals(0.7, part.trust());
        assertEquals("memory", part.category());
    }

    @Test
    void memoryPart_rejectsTrustOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> new MemoryPart("t", "x", 1.5));
        assertThrows(IllegalArgumentException.class, () -> new MemoryPart("t", "x", -0.01));
    }

    // --- SessionMetadataPart ---

    @Test
    void sessionMetadataPart_hasCorrectMetadata() {
        var part = new SessionMetadataPart("discord", "room-42", "session content");
        assertEquals("channel:discord", part.provenance());
        assertEquals(0.95, part.trust());
        assertEquals("session_metadata", part.category());
    }

    // --- SummaryPart ---

    @Test
    void summaryPart_trustDegradesWith_summarizationRounds() {
        assertEquals(0.9, new SummaryPart("s", 0).trust(), 0.001);
        assertEquals(0.8, new SummaryPart("s", 1).trust(), 0.001);
        assertEquals(0.7, new SummaryPart("s", 2).trust(), 0.001);
        assertEquals(0.6, new SummaryPart("s", 3).trust(), 0.001);
        // Floor at 0.5
        assertEquals(0.5, new SummaryPart("s", 5).trust(), 0.001);
        assertEquals(0.5, new SummaryPart("s", 10).trust(), 0.001);
    }

    @Test
    void summaryPart_rejectsNegativeRounds() {
        assertThrows(IllegalArgumentException.class, () -> new SummaryPart("s", -1));
    }

    @Test
    void summaryPart_hasCorrectMetadata() {
        var part = new SummaryPart("summary", 0);
        assertEquals("session_summary", part.provenance());
        assertEquals("summary", part.category());
    }

    // --- HistoryMessagePart ---

    @Test
    void historyMessagePart_delegatesContentToMessage() {
        var msg = new Message("user", "hello world");
        var part = HistoryMessagePart.of(msg);
        assertEquals("hello world", part.content());
        assertEquals("session_history:user", part.provenance());
        assertEquals("history", part.category());
    }

    @Test
    void historyMessagePart_rejectsNullMessage() {
        assertThrows(NullPointerException.class, () -> HistoryMessagePart.of(null));
    }

    @Test
    void historyMessagePart_baselineTrustForRecentMessage() {
        // A message with no timestamp → trust = 0.85 baseline
        var msg = new Message("assistant", "reply");
        var part = HistoryMessagePart.of(msg);
        assertEquals(0.85, part.trust(), 0.01);
    }

    @Test
    void historyMessagePart_floorsTrustForVeryOldMessages() {
        // Timestamp 200 hours ago => 0.85 - 2.0 = -1.15, floored to 0.5
        Instant veryOld = Instant.now().minus(200, ChronoUnit.HOURS);
        var msg = new Message("user", "old", null, null, veryOld);
        var part = HistoryMessagePart.of(msg);
        assertEquals(0.5, part.trust(), 0.001);
    }

    @Test
    void historyMessagePart_doesNotInflateTrustForFutureTimestamp() {
        // A future timestamp should not push trust above 0.85
        Instant future = Instant.now().plus(10, ChronoUnit.HOURS);
        var msg = new Message("user", "future", null, null, future);
        var part = HistoryMessagePart.of(msg);
        // Math.max(0, -10) = 0 hours → trust = 0.85
        assertEquals(0.85, part.trust(), 0.01);
    }

    @Test
    void historyMessagePart_nullTimestampReturnsBaseline() {
        var msg = new Message("user", "content", null, null, null);
        var part = HistoryMessagePart.of(msg);
        assertEquals(0.85, part.trust(), 0.001);
    }

    @Test
    void historyMessagePart_trustIsDeterministicAcrossMultipleCalls() {
        // trust() must return the same value on every call (captured at construction)
        Instant tenHoursAgo = Instant.now().minus(10, ChronoUnit.HOURS);
        var msg = new Message("user", "old", null, null, tenHoursAgo);
        var part = HistoryMessagePart.of(msg);
        double first = part.trust();
        double second = part.trust();
        assertEquals(first, second, 0.0, "trust() must be stable across calls");
        assertEquals(0.75, first, 0.01); // 0.85 - 10*0.01 = 0.75
    }

    // --- UserInputPart ---

    @Test
    void userInputPart_hasCorrectProvenance() {
        var part = new UserInputPart("telegram", "hi", 0.75);
        assertEquals("user_input:telegram", part.provenance());
        assertEquals(0.75, part.trust());
        assertEquals("user_input", part.category());
    }

    @Test
    void userInputPart_rejectsTrustOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> new UserInputPart("cli", "x", 1.1));
        assertThrows(IllegalArgumentException.class, () -> new UserInputPart("cli", "x", -0.5));
    }

    // --- ToolResultPart ---

    @Test
    void toolResultPart_hasCorrectProvenance() {
        var part = new ToolResultPart("web_fetch", "call-1", "result", 0.5);
        assertEquals("tool_result:web_fetch", part.provenance());
        assertEquals(0.5, part.trust());
        assertEquals("tool_result", part.category());
    }

    @Test
    void toolResultPart_rejectsTrustOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> new ToolResultPart("t", "id", "c", -0.1));
        assertThrows(IllegalArgumentException.class, () -> new ToolResultPart("t", "id", "c", 1.5));
    }

    // --- HeartbeatTriggerPart ---

    @Test
    void heartbeatTriggerPart_hasCorrectMetadata() {
        var part = new HeartbeatTriggerPart("check status");
        assertEquals("cron_trigger", part.provenance());
        assertEquals(1.0, part.trust());
        assertEquals("heartbeat", part.category());
        assertEquals("check status", part.content());
    }
}
