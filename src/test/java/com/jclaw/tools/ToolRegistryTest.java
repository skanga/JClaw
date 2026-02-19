// src/test/java/com/jclaw/tools/ToolRegistryTest.java
package com.jclaw.tools;

import com.jclaw.runtime.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ToolRegistryTest {
    private static class ContextualCaptureTool implements Tool, ContextualTool {
        private final AtomicReference<String> channel = new AtomicReference<>();
        private final AtomicReference<String> chatId = new AtomicReference<>();
        private final String name;
        private final ToolResult result;
        private final boolean fail;

        ContextualCaptureTool(String name, ToolResult result, boolean fail) {
            this.name = name;
            this.result = result;
            this.fail = fail;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String description() {
            return "tool " + name;
        }

        @Override
        public Map<String, Object> parameters() {
            return Map.of();
        }

        @Override
        public ToolResult execute(Map<String, Object> args) {
            if (fail) {
                throw new IllegalStateException("boom");
            }
            return result;
        }

        @Override
        public void setContext(String channel, String chatId) {
            this.channel.set(channel);
            this.chatId.set(chatId);
        }

        String capturedChannel() {
            return channel.get();
        }

        String capturedChatId() {
            return chatId.get();
        }
    }

    private static class ArgsCaptureTool implements Tool {
        private Map<String, Object> receivedArgs;

        @Override
        public String name() {
            return "args_tool";
        }

        @Override
        public String description() {
            return "tool args";
        }

        @Override
        public Map<String, Object> parameters() {
            return Map.of();
        }

        @Override
        public ToolResult execute(Map<String, Object> args) {
            receivedArgs = args;
            return ToolResult.success("ok");
        }

        Map<String, Object> receivedArgs() {
            return receivedArgs;
        }
    }

    @Test
    void testRegisterAndGetTool() {
        ToolRegistry registry = new ToolRegistry();
        Tool mockTool = new Tool() {
            @Override
            public String name() {
                return "test_tool";
            }

            @Override
            public String description() {
                return "A test tool";
            }

            @Override
            public Map<String, Object> parameters() {
                return Map.of();
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                return ToolResult.success("test result");
            }
        };

        registry.register(mockTool);
        assertTrue(registry.hasTool("test_tool"));
        assertEquals(mockTool, registry.getTool("test_tool"));
    }

    @Test
    void testToolResultTypes() {
        ToolResult success = ToolResult.success("data");
        assertFalse(success.isError());
        assertEquals("data", success.forLLM());

        ToolResult error = ToolResult.error("error message");
        assertTrue(error.isError());
        assertTrue(error.forLLM().contains("error message"));
    }

    @Test
    void testExecuteWithContextInjectsContextIntoContextualTool() {
        ToolRegistry registry = new ToolRegistry();
        ContextualCaptureTool tool = new ContextualCaptureTool("ctx_tool", ToolResult.success("ok"), false);
        registry.register(tool);

        ToolResult result = registry.executeWithContext(
            "ctx_tool",
            Map.of(),
            "discord",
            "chat-1",
            ExecutionContext.none()
        );

        assertEquals("ok", result.forLLM());
        assertEquals("discord", tool.capturedChannel());
        assertEquals("chat-1", tool.capturedChatId());
    }

    @Test
    void testExecuteWithContextSkipsContextWhenMetadataMissing() {
        ToolRegistry registry = new ToolRegistry();
        ContextualCaptureTool tool = new ContextualCaptureTool("skip_ctx_tool", ToolResult.success("ok"), false);
        registry.register(tool);

        ToolResult result = registry.executeWithContext(
            "skip_ctx_tool",
            Map.of(),
            "   ",
            null,
            ExecutionContext.none()
        );

        assertEquals("ok", result.forLLM());
        assertNull(tool.capturedChannel());
    }

    @Test
    void testExecuteWithContextReturnsErrorWhenToolThrows() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ContextualCaptureTool("error_tool", null, true));

        ToolResult result = registry.executeWithContext(
            "error_tool",
            Map.of(),
            "discord",
            "chat-1",
            ExecutionContext.none()
        );

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("Tool execution failed"));
        assertEquals("Tool execution failed: boom", result.forLLM());
    }

    @Test
    void testExecuteWithContextReturnsErrorWhenToolMissing() {
        ToolRegistry registry = new ToolRegistry();

        ToolResult result = registry.executeWithContext(
            "missing",
            Map.of(),
            "discord",
            "chat-1",
            ExecutionContext.none()
        );

        assertTrue(result.isError());
        assertEquals("tool \"missing\" not found", result.forLLM());
    }

    @Test
    void testCountListAndAllTools() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ContextualCaptureTool("first", ToolResult.success("first"), false));
        registry.register(new ContextualCaptureTool("second", ToolResult.success("second"), false));

        assertEquals(2, registry.count());
        assertEquals(2, registry.list().size());
        assertEquals(2, registry.getAllTools().size());
    }

    @Test
    void testGetSummaries() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ContextualCaptureTool("one", ToolResult.success("first"), false));
        registry.register(new ContextualCaptureTool("two", ToolResult.success("second"), false));

        var summaries = registry.getSummaries();
        assertTrue(summaries.contains("- `one` - tool one"));
        assertTrue(summaries.contains("- `two` - tool two"));
    }

    @Test
    void testToolListingIsDeterministic() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ContextualCaptureTool("zebra", ToolResult.success("z"), false));
        registry.register(new ContextualCaptureTool("alpha", ToolResult.success("a"), false));

        List<String> names = registry.list();
        List<String> summaries = registry.getSummaries();

        assertEquals(List.of("alpha", "zebra"), names);
        assertTrue(summaries.get(0).startsWith("- `alpha`"));
        assertTrue(summaries.get(1).startsWith("- `zebra`"));
    }

    @Test
    void testExecuteWithContextHandlesNullMapAsEmpty() {
        ToolRegistry registry = new ToolRegistry();
        ArgsCaptureTool tool = new ArgsCaptureTool();
        registry.register(tool);

        ToolResult result = registry.executeWithContext("args_tool", null, "", "", null);
        assertEquals("ok", result.forLLM());
        assertNotNull(tool.receivedArgs());
        assertEquals(Map.of(), tool.receivedArgs());
    }

    @Test
    void testTruncateArgsProducesSummary() throws Exception {
        var method = ToolRegistry.class.getDeclaredMethod("truncateArgs", Map.class);
        method.setAccessible(true);

        @SuppressWarnings("unchecked")
        String empty = (String) method.invoke(null, (Object) Map.of());
        assertEquals("{}", empty);

        String longPayload = "x".repeat(200);
        String truncated = (String) method.invoke(null, (Object) Map.of("payload", longPayload));
        assertTrue(truncated.startsWith("{payload="));
        assertTrue(truncated.endsWith("..."));
    }
}
