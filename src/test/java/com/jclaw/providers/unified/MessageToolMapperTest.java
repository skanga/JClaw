package com.jclaw.providers.unified;

import com.jclaw.providers.LLMProvider;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import com.jclaw.tools.ToolResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageToolMapperTest {

    @Test
    void preservesToolCallIdNameAndArgumentsWhenMappingAssistantMessages() {
        Message assistantWithTool = new Message(
            "assistant",
            "Calling tool",
            List.of(Map.of(
                "id", "call_1",
                "name", "read_file",
                "arguments", Map.of("path", "README.md")
            )),
            null
        );

        List<UnifiedProviderRequest.RequestMessage> mapped = MessageToolMapper.toRequestMessages(
            List.of(assistantWithTool)
        );

        assertEquals(1, mapped.size());
        assertEquals(1, mapped.getFirst().toolCalls().size());
        assertEquals("call_1", mapped.getFirst().toolCalls().getFirst().id());
        assertEquals("read_file", mapped.getFirst().toolCalls().getFirst().name());
        assertEquals("README.md", mapped.getFirst().toolCalls().getFirst().arguments().get("path"));
    }

    @Test
    void handlesAssistantToolCallsAndToolResultMessages() {
        Object toolCalls = List.of(Map.of(
            "id", "call_2",
            "function", Map.of(
                "name", "write_file",
                "arguments", "{\"path\":\"a.txt\",\"content\":\"hello\"}"
            )
        ));

        List<UnifiedProviderRequest.RequestMessage> mapped = MessageToolMapper.toRequestMessages(
            List.of(
                new Message("assistant", "Writing file", toolCalls, null),
                new Message("tool", "done", null, "call_2")
            )
        );

        assertEquals(2, mapped.size());
        assertEquals("assistant", mapped.get(0).role());
        assertEquals("write_file", mapped.get(0).toolCalls().getFirst().name());
        assertEquals("a.txt", mapped.get(0).toolCalls().getFirst().arguments().get("path"));
        assertEquals("tool", mapped.get(1).role());
        assertEquals("call_2", mapped.get(1).toolCallId());
        assertEquals("done", mapped.get(1).content());
    }

    @Test
    void mapsUnifiedToolCallsBackToProviderToolCalls() {
        List<LLMProvider.ToolCall> mapped = MessageToolMapper.toProviderToolCalls(
            List.of(new UnifiedToolCall("call_3", "exec", Map.of("command", "echo hi")))
        );

        assertEquals(1, mapped.size());
        assertEquals("call_3", mapped.getFirst().id());
        assertEquals("exec", mapped.getFirst().name());
        assertEquals("echo hi", mapped.getFirst().arguments().get("command"));
    }

    @Test
    void mapsToolsToUnifiedRequestTools() {
        List<UnifiedProviderRequest.RequestTool> mapped = MessageToolMapper.toRequestTools(List.of(sampleTool()));
        assertEquals(1, mapped.size());
        assertEquals("sample_tool", mapped.getFirst().name());
        assertTrue(mapped.getFirst().parameters().containsKey("properties"));
    }

    private static Tool sampleTool() {
        return new Tool() {
            @Override
            public String name() {
                return "sample_tool";
            }

            @Override
            public String description() {
                return "Sample tool";
            }

            @Override
            public Map<String, Object> parameters() {
                return Map.of(
                    "type", "object",
                    "properties", Map.of("value", Map.of("type", "string"))
                );
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                return ToolResult.success("ok");
            }
        };
    }
}
