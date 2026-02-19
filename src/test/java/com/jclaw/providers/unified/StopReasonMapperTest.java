package com.jclaw.providers.unified;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StopReasonMapperTest {

    @Test
    void normalizesStopFamilyToEndTurn() {
        assertEquals("end_turn", StopReasonMapper.normalize("stop", List.of()));
        assertEquals("end_turn", StopReasonMapper.normalize("completed", List.of()));
        assertEquals("end_turn", StopReasonMapper.normalize(null, List.of()));
    }

    @Test
    void normalizesToolCallFamilyToToolCalls() {
        assertEquals("tool_calls", StopReasonMapper.normalize("tool_use", List.of()));
        assertEquals("tool_calls", StopReasonMapper.normalize("function_call", List.of()));
    }

    @Test
    void normalizesLengthFamilyToMaxTokens() {
        assertEquals("max_tokens", StopReasonMapper.normalize("length", List.of()));
        assertEquals("max_tokens", StopReasonMapper.normalize("incomplete", List.of()));
    }

    @Test
    void normalizesErrorFamilyToError() {
        assertEquals("error", StopReasonMapper.normalize("error", List.of()));
        assertEquals("error", StopReasonMapper.normalize("failed", List.of()));
        assertEquals("error", StopReasonMapper.normalize("cancelled", List.of()));
    }

    @Test
    void toolCallsTakePriorityOverBackendStopReason() {
        assertEquals(
            "tool_calls",
            StopReasonMapper.normalize("stop", List.of(new UnifiedToolCall("call_1", "read_file", Map.of())))
        );
    }
}
