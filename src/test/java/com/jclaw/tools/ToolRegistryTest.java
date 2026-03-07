// src/test/java/com/jclaw/tools/ToolRegistryTest.java
package com.jclaw.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.security.ActionPolicy;
import com.jclaw.security.ActionPolicyEngine;
import com.jclaw.util.AuditLogger;
import com.jclaw.util.AuditRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ToolRegistryTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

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
    void registerAndGetTool() {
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
    void toolResultTypes() {
        ToolResult success = ToolResult.success("data");
        assertFalse(success.isError());
        assertEquals("data", success.forLLM());

        ToolResult error = ToolResult.error("error message");
        assertTrue(error.isError());
        assertTrue(error.forLLM().contains("error message"));
    }

    @Test
    void executeWithContextInjectsContextIntoContextualTool() {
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
    void executeWithContextSkipsContextWhenMetadataMissing() {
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
    void executeWithContextReturnsErrorWhenToolThrows() {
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
    void executeWithContextReturnsErrorWhenToolMissing() {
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
    void countListAndAllTools() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ContextualCaptureTool("first", ToolResult.success("first"), false));
        registry.register(new ContextualCaptureTool("second", ToolResult.success("second"), false));

        assertEquals(2, registry.count());
        assertEquals(2, registry.list().size());
        assertEquals(2, registry.getAllTools().size());
    }

    @Test
    void getSummaries() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ContextualCaptureTool("one", ToolResult.success("first"), false));
        registry.register(new ContextualCaptureTool("two", ToolResult.success("second"), false));

        var summaries = registry.getSummaries();
        assertTrue(summaries.contains("- `one` - tool one"));
        assertTrue(summaries.contains("- `two` - tool two"));
    }

    @Test
    void toolListingIsDeterministic() {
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
    void executeWithContextHandlesNullMapAsEmpty() {
        ToolRegistry registry = new ToolRegistry();
        ArgsCaptureTool tool = new ArgsCaptureTool();
        registry.register(tool);

        ToolResult result = registry.executeWithContext("args_tool", null, "", "", null);
        assertEquals("ok", result.forLLM());
        assertNotNull(tool.receivedArgs());
        assertEquals(Map.of(), tool.receivedArgs());
    }

    @Test
    void sanitizeArgsForLogTruncatesLargeInputs() throws Exception {
        var method = ToolRegistry.class.getDeclaredMethod("sanitizeArgsForLog", Map.class);
        method.setAccessible(true);

        @SuppressWarnings("unchecked")
        String empty = (String) method.invoke(null, (Object) Map.of());
        assertEquals("{}", empty);

        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        for (int i = 0; i < 4; i++) {
            payload.put("payload_" + i, "x".repeat(300));
        }

        String truncated = (String) method.invoke(null, (Object) payload);
        assertTrue(truncated.startsWith("{payload_0="));
        assertTrue(truncated.endsWith("..."));
        assertTrue(truncated.length() <= 503);
    }

    @Test
    void executeWithContextDeniesToolWhenPolicyBlocksCommand() {
        ActionPolicy policy = new ActionPolicy(
            null,
            new ActionPolicy.ShellPolicy(List.of("echo"), List.of("echo")),
            null,
            null,
            null
        );
        ToolRegistry registry = new ToolRegistry(null, new ActionPolicyEngine(policy));
        registry.register(new ContextualCaptureTool("exec", ToolResult.success("ok"), false));

        ToolResult result = registry.executeWithContext(
            "exec",
            Map.of("command", "echo hello"),
            "discord",
            "chat-1",
            "session-a",
            "call-1",
            ExecutionContext.none()
        );

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("policy"));
    }

    @Test
    void executeWithContextReturnsDryRunWithoutExecutingTool() {
        ActionPolicy policy = new ActionPolicy(
            null,
            null,
            null,
            new ActionPolicy.DryRunPolicy(true, true, true),
            null
        );
        AtomicReference<Boolean> executed = new AtomicReference<>(false);
        Tool dryRunTool = new Tool() {
            @Override
            public String name() {
                return "write_file";
            }

            @Override
            public String description() {
                return "write tool";
            }

            @Override
            public Map<String, Object> parameters() {
                return Map.of();
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                executed.set(true);
                return ToolResult.success("wrote");
            }
        };

        ToolRegistry registry = new ToolRegistry(null, new ActionPolicyEngine(policy));
        registry.register(dryRunTool);

        ToolResult result = registry.executeWithContext(
            "write_file",
            Map.of("path", "x.txt", "content", "hello"),
            "discord",
            "chat-1",
            "session-a",
            "call-2",
            ExecutionContext.none()
        );

        assertFalse(executed.get());
        assertFalse(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("dry-run"));
    }

    @Test
    void executeWithContextBlocksToolOutsideActiveSkillCapabilities() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ContextualCaptureTool("exec", ToolResult.success("ok"), false));

        ToolResult result = registry.executeWithContext(
            "exec",
            Map.of("command", "echo hi"),
            "discord",
            "chat-1",
            "session-a",
            "call-3",
            Set.of("read"),
            ExecutionContext.none()
        );

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("active skill capabilities"));
        assertTrue(result.forLLM().contains("shell"));
    }

    @Test
    void executeWithContextAllowsToolInsideActiveSkillCapabilities() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ContextualCaptureTool("exec", ToolResult.success("ok"), false));

        ToolResult result = registry.executeWithContext(
            "exec",
            Map.of("command", "echo hi"),
            "discord",
            "chat-1",
            "session-a",
            "call-4",
            Set.of("shell"),
            ExecutionContext.none()
        );

        assertFalse(result.isError());
        assertEquals("ok", result.forLLM());
    }

    @Test
    void executeWithContextAuditsUseSkillAsSkillActivated(@TempDir Path tempDir) throws Exception {
        Path auditPath = tempDir.resolve("tool-audit.jsonl");
        ToolRegistry registry = new ToolRegistry(new AuditLogger(auditPath));
        registry.register(new ContextualCaptureTool("use_skill", ToolResult.success("activated"), false));

        ToolResult result = registry.executeWithContext(
            "use_skill",
            Map.of("skill", "weather"),
            "cli",
            "default",
            "cli:default",
            "call-skill-1",
            ExecutionContext.none()
        );

        assertFalse(result.isError());

        List<String> lines = Files.readAllLines(auditPath);
        assertEquals(1, lines.size());

        AuditRecord record = MAPPER.readValue(lines.getFirst(), AuditRecord.class);
        assertEquals("skill_activated", record.eventType());
        assertEquals("use_skill", record.tool());
    }

    @Test
    void executeWithContextAuditsActiveSkillOnAuthorizedToolExecution(@TempDir Path tempDir) throws Exception {
        Path auditPath = tempDir.resolve("tool-audit.jsonl");
        ToolRegistry registry = new ToolRegistry(new AuditLogger(auditPath));
        registry.register(new ContextualCaptureTool("exec", ToolResult.success("ok"), false));

        ToolResult result = registry.executeWithContext(
            "exec",
            Map.of("command", "echo hi"),
            "cli",
            "default",
            "cli:default",
            "call-exec-1",
            Set.of("shell"),
            "ops",
            ExecutionContext.none()
        );

        assertFalse(result.isError());

        AuditRecord record = MAPPER.readValue(Files.readAllLines(auditPath).getFirst(), AuditRecord.class);
        assertEquals("ops", record.activeSkill());
        assertEquals("exec", record.tool());
        assertEquals("tool_success", record.eventType());
    }

    @Test
    void executeWithContextAuditsClearSkillAsSkillCleared(@TempDir Path tempDir) throws Exception {
        Path auditPath = tempDir.resolve("tool-audit.jsonl");
        ToolRegistry registry = new ToolRegistry(new AuditLogger(auditPath));
        registry.register(new ClearSkillTool());

        ToolResult result = registry.executeWithContext(
            "clear_skill",
            Map.of(),
            "cli",
            "default",
            "cli:default",
            "call-clear-1",
            ExecutionContext.none()
        );

        assertFalse(result.isError());

        AuditRecord record = MAPPER.readValue(Files.readAllLines(auditPath).getFirst(), AuditRecord.class);
        assertEquals("skill_cleared", record.eventType());
        assertEquals("clear_skill", record.tool());
    }
}
