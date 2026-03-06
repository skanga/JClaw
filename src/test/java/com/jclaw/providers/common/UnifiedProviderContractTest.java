package com.jclaw.providers.common;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnifiedProviderContractTest {

    @Test
    void requestCarriesMessagesToolsModelAndOptions() {
        Map<String, Object> args = Map.of("path", "README.md", "recursive", true);
        ToolCall toolCall = new ToolCall("call_1", "read_file", args);

        ProviderRequest.RequestMessage assistantMessage = new ProviderRequest.RequestMessage(
            "assistant",
            "Calling tool",
            List.of(toolCall),
            null
        );

        ProviderRequest.RequestTool tool = new ProviderRequest.RequestTool(
            "read_file",
            "Read file contents",
            Map.of(
                "type", "object",
                "properties", Map.of(
                    "path", Map.of("type", "string")
                )
            )
        );

        ProviderRequest request = new ProviderRequest(
            List.of(
                new ProviderRequest.RequestMessage("user", "Open README", List.of(), null),
                assistantMessage
            ),
            List.of(tool),
            "gpt-4o-mini",
            Map.of("max_tokens", 4096, "temperature", 0.2)
        );

        assertEquals(2, request.messages().size());
        assertEquals(1, request.tools().size());
        assertEquals("gpt-4o-mini", request.model());
        assertEquals(4096, request.options().get("max_tokens"));
        assertEquals("read_file", request.messages().get(1).toolCalls().getFirst().name());
    }

    @Test
    void responseCarriesContentToolCallsAndStopReason() {
        ProviderResponse response = new ProviderResponse(
            "Done",
            List.of(new ToolCall("call_2", "write_file", Map.of("path", "a.txt"))),
            "tool_calls"
        );

        assertEquals("Done", response.content());
        assertEquals(1, response.toolCalls().size());
        assertEquals("tool_calls", response.stopReason());
    }

    @Test
    void toolCallArgumentsRemainStructuredMap() {
        Map<String, Object> arguments = Map.of(
            "count", 3,
            "flags", List.of("a", "b"),
            "nested", Map.of("enabled", true)
        );
        ToolCall toolCall = new ToolCall("call_3", "sample_tool", arguments);

        assertNotNull(toolCall.arguments());
        assertEquals(arguments, toolCall.arguments());
        assertTrue(toolCall.arguments().get("nested") instanceof Map<?, ?>);
        assertEquals(true, ((Map<?, ?>) toolCall.arguments().get("nested")).get("enabled"));
    }
}
