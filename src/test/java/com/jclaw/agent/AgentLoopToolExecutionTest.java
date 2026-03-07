package com.jclaw.agent;

import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.jclaw.providers.LLMProvider;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import com.jclaw.tools.ToolResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.util.JsonMappers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests the iterative tool execution loop in AgentLoop
 */
class AgentLoopToolExecutionTest {
    private static final ObjectMapper MAPPER = JsonMappers.json();

    @Test
    void toolExecutionLoop(@TempDir Path tempDir) {
        Config config = ConfigLoader.createDefault();
        AtomicInteger toolCallCount = new AtomicInteger(0);

        // Mock LLM that requests a tool, then responds normally
        LLMProvider mockProvider = (messages, tools) -> {
            // First call: request tool
            if (toolCallCount.get() == 0) {
                return new LLMProvider.LLMResponse(
                    "Let me check that for you.",
                    List.of(new LLMProvider.ToolCall(
                        "call_1",
                        "test_tool",
                        Map.of("query", "test")
                    )),
                    "tool_calls"
                );
            }
            // Second call: respond after tool execution
            else {
                return new LLMProvider.LLMResponse(
                    "The tool returned: success!",
                    List.of(),
                    "end_turn"
                );
            }
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);

        // Register mock tool
        agent.registerTool(new Tool() {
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
                return Map.of("type", "object");
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                toolCallCount.incrementAndGet();
                return ToolResult.success("Tool executed with: " + args.get("query"));
            }
        });

        // Process message
        String response = agent.processDirect("Test message", "test-session");

        // Verify tool was called
        assertEquals(1, toolCallCount.get(), "Tool should be called once");

        // Verify final response includes tool result
        assertTrue(response.contains("success"), "Response should mention tool success");
    }

    @Test
    void toolExecutionWritesAuditLog(@TempDir Path tempDir) throws IOException {
        Config config = ConfigLoader.createDefault()
            .withAudit(new Config.AuditConfig(true, ".jclaw/tool-audit.jsonl", 5_000_000L));
        AtomicInteger toolCallCount = new AtomicInteger(0);

        LLMProvider mockProvider = (messages, tools) -> {
            if (toolCallCount.getAndIncrement() == 0) {
                return new LLMProvider.LLMResponse(
                    "Need write tool",
                    List.of(new LLMProvider.ToolCall(
                        "call-001",
                        "test_tool",
                        Map.of("path", "tmp.txt", "password", "secret")
                    )),
                    "tool_calls"
                );
            }
            return new LLMProvider.LLMResponse("tool done", List.of(), "end_turn");
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);
        agent.registerTool(new com.jclaw.tools.Tool() {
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
                return Map.of("type", "object");
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                return ToolResult.success("ok");
            }
        });

        agent.processDirect("audit run", "audit-session");

        Path auditFile = tempDir.resolve(".jclaw/tool-audit.jsonl");
        assertTrue(Files.exists(auditFile), "Expected tool audit file to be created");
        List<String> lines = Files.readAllLines(auditFile);
        assertEquals(1, lines.size());

        JsonNode event = MAPPER.readTree(lines.getFirst());
        assertEquals("audit-session", event.path("session_key").asText());
        assertEquals("test_tool", event.path("tool").asText());
        assertEquals("call-001", event.path("call_id").asText());
        assertTrue(event.path("duration_ms").asLong() >= 0);
        assertEquals(true, event.path("success").asBoolean());
        assertTrue(event.path("timestamp").isTextual());
        assertTrue(event.path("error").isNull());
        assertEquals("[REDACTED]", event.path("arguments").path("password").asText());
    }

    @Test
    void useSkillExecutionWritesActiveSkillIntoAuditLog(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault()
            .withAudit(new Config.AuditConfig(true, ".jclaw/tool-audit.jsonl", 5_000_000L));
        Path skillDir = tempDir.resolve("skills").resolve("ops");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("manifest.json"), """
            {
              "name": "ops",
              "description": "Operations helper",
              "version": "1.0.0",
              "capabilities": ["shell"]
            }
            """);
        Files.writeString(skillDir.resolve("SKILL.md"), "Run operations carefully.");

        LLMProvider provider = new LLMProvider() {
            private int calls = 0;

            @Override
            public LLMResponse generate(List<Message> messages, List<Tool> tools) {
                calls++;
                if (calls == 1) {
                    return new LLMResponse(
                        "Activate ops",
                        List.of(new ToolCall("call-1", "use_skill", Map.of("skill", "ops"))),
                        "tool_calls"
                    );
                }
                if (calls == 2) {
                    return new LLMResponse(
                        "Run shell",
                        List.of(new ToolCall("call-2", "exec", Map.of("command", isWindows() ? "cmd /c echo hi" : "echo hi"))),
                        "tool_calls"
                    );
                }
                return new LLMResponse("done", List.of(), "end_turn");
            }
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        agent.processDirect("use ops", "session-a");

        Path auditFile = tempDir.resolve(".jclaw/tool-audit.jsonl");
        List<String> lines = Files.readAllLines(auditFile);
        assertEquals(2, lines.size());

        JsonNode activation = MAPPER.readTree(lines.get(0));
        JsonNode exec = MAPPER.readTree(lines.get(1));
        assertEquals("skill_activated", activation.path("event_type").asText());
        assertEquals("", activation.path("active_skill").asText());
        assertEquals("tool_success", exec.path("event_type").asText());
        assertEquals("ops", exec.path("active_skill").asText());
        assertEquals("exec", exec.path("tool").asText());
    }

    @Test
    void activeSkillDoesNotLeakIntoLaterAssistantTurnWithoutReactivation(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault()
            .withAudit(new Config.AuditConfig(true, ".jclaw/tool-audit.jsonl", 5_000_000L));
        Path skillDir = tempDir.resolve("skills").resolve("ops");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("manifest.json"), """
            {
              "name": "ops",
              "description": "Operations helper",
              "version": "1.0.0",
              "capabilities": ["shell"]
            }
            """);
        Files.writeString(skillDir.resolve("SKILL.md"), "Run operations carefully.");

        LLMProvider provider = new LLMProvider() {
            private int calls = 0;

            @Override
            public LLMResponse generate(List<Message> messages, List<Tool> tools) {
                calls++;
                if (calls == 1) {
                    return new LLMResponse(
                        "Activate ops",
                        List.of(new ToolCall("call-1", "use_skill", Map.of("skill", "ops"))),
                        "tool_calls"
                    );
                }
                if (calls == 2) {
                    return new LLMResponse(
                        "Run shell now",
                        List.of(new ToolCall("call-2", "exec", Map.of("command", isWindows() ? "cmd /c echo first" : "echo first"))),
                        "tool_calls"
                    );
                }
                if (calls == 3) {
                    return new LLMResponse(
                        "Run shell again without reactivation",
                        List.of(new ToolCall("call-3", "exec", Map.of("command", isWindows() ? "cmd /c echo second" : "echo second"))),
                        "tool_calls"
                    );
                }
                return new LLMResponse("done", List.of(), "end_turn");
            }
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        agent.processDirect("use ops", "session-b");

        Path auditFile = tempDir.resolve(".jclaw/tool-audit.jsonl");
        List<String> lines = Files.readAllLines(auditFile);
        assertEquals(3, lines.size());

        JsonNode firstExec = MAPPER.readTree(lines.get(1));
        JsonNode secondExec = MAPPER.readTree(lines.get(2));
        assertEquals("ops", firstExec.path("active_skill").asText());
        assertEquals("", secondExec.path("active_skill").asText());
    }

    @Test
    void returnsResponseWithNoToolCalls(@TempDir Path tempDir) {
        Config config = ConfigLoader.createDefault();

        // Mock LLM that never calls tools
        LLMProvider mockProvider = (messages, tools) ->
            new LLMProvider.LLMResponse(
                "Direct answer without tools",
                List.of(),
                "end_turn"
            );

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);

        String response = agent.processDirect("Simple question", "test-session");

        assertEquals("Direct answer without tools", response);
    }

    @Test
    void stopsAtMaxIterations(@TempDir Path tempDir) {
        Config baseConfig = ConfigLoader.createDefault();
        Config.AgentDefaults defaults = baseConfig.agents().defaults();
        // Keep this test deterministic by avoiding async summarization side-effects.
        Config config = ConfigLoader.createDefault()
            .withAgents(new Config.AgentsConfig(new Config.AgentDefaults(
                defaults.workspace(),
                defaults.restrictToWorkspace(),
                defaults.provider(),
                defaults.model(),
                defaults.maxTokens(),
                defaults.temperature(),
                5
            )));
        AtomicInteger callCount = new AtomicInteger(0);

        // Mock LLM that keeps requesting tools (infinite loop scenario)
        LLMProvider mockProvider = (messages, tools) -> {
            callCount.incrementAndGet();
            return new LLMProvider.LLMResponse(
                "Requesting tool again",
                List.of(new LLMProvider.ToolCall(
                    "call_" + callCount.get(),
                    "test_tool",
                    Map.of()
                )),
                "tool_calls"
            );
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);

        // Register mock tool
        agent.registerTool(new Tool() {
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
                return Map.of("type", "object");
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                return ToolResult.success("OK");
            }
        });

        String response = agent.processDirect("Test", "test-session");

        // Should stop at configured max iterations.
        assertTrue(callCount.get() <= config.agents().defaults().maxToolIterations(),
            "Should not exceed max iterations");
        assertTrue(response.contains("iteration limit") || response.contains("completed"),
            "Response should indicate completion or limit reached");
    }

    @Test
    void multipleToolCalls(@TempDir Path tempDir) {
        Config config = ConfigLoader.createDefault();
        List<String> executedTools = new ArrayList<>();

        // Mock LLM that calls multiple tools in sequence
        LLMProvider mockProvider = new LLMProvider() {
            private int callNumber = 0;

            @Override
            public LLMResponse generate(List<Message> messages, List<Tool> tools) {
                callNumber++;
                if (callNumber == 1) {
                    // First: call tool_a and tool_b
                    return new LLMResponse(
                        "Calling two tools",
                        List.of(
                            new ToolCall("call_1", "tool_a", Map.of()),
                            new ToolCall("call_2", "tool_b", Map.of())
                        ),
                        "tool_calls"
                    );
                } else {
                    // Second: finish with results
                    return new LLMResponse(
                        "Both tools completed successfully!",
                        List.of(),
                        "end_turn"
                    );
                }
            }
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, mockProvider);

        // Register tools
        agent.registerTool(createMockTool("tool_a", executedTools));
        agent.registerTool(createMockTool("tool_b", executedTools));

        String response = agent.processDirect("Test", "test-session");

        // Verify both tools were executed
        assertEquals(2, executedTools.size());
        assertTrue(executedTools.contains("tool_a"));
        assertTrue(executedTools.contains("tool_b"));
        assertTrue(response.contains("completed successfully"));
    }

    @Test
    void asyncSpawnCompletionUsesMessageCallback(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        CountDownLatch completionLatch = new CountDownLatch(1);
        AtomicReference<String> deliveredMessage = new AtomicReference<>();

        LLMProvider provider = (messages, tools) -> {
            boolean subagentInvocation = !messages.isEmpty()
                && "system".equals(messages.get(0).role())
                && messages.get(0).content() != null
                && messages.get(0).content().contains("You are a subagent");

            if (subagentInvocation) {
                return new LLMProvider.LLMResponse("subagent-finished", List.of(), "end_turn");
            }

            boolean hasToolResult = messages.stream().anyMatch(m -> "tool".equals(m.role()));
            if (!hasToolResult) {
                return new LLMProvider.LLMResponse(
                    "Spawning background task",
                    List.of(new LLMProvider.ToolCall(
                        "call_spawn",
                        "spawn",
                        Map.of("task", "background work", "label", "bg-task")
                    )),
                    "tool_calls"
                );
            }
            return new LLMProvider.LLMResponse("Main response complete", List.of(), "end_turn");
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        agent.setMessageSendCallback((channel, chatId, content) -> {
            deliveredMessage.set(channel + ":" + chatId + "::" + content);
            completionLatch.countDown();
        });

        String response = agent.processDirect("Run async task", "telegram:chat-1");
        assertEquals("Main response complete", response);

        assertTrue(completionLatch.await(3, TimeUnit.SECONDS), "Expected async spawn completion delivery");
        String delivery = deliveredMessage.get();
        assertNotNull(delivery);
        assertTrue(delivery.contains("telegram:chat-1"));
        assertTrue(delivery.contains("bg-task"));
    }

    @Test
    void providerErrorIsNotStoredAsAssistantContent(@TempDir Path tempDir) {
        Config config = ConfigLoader.createDefault();
        AtomicInteger invocation = new AtomicInteger(0);
        AtomicReference<List<Message>> secondCallMessages = new AtomicReference<>();

        LLMProvider provider = (messages, tools) -> {
            if (invocation.incrementAndGet() == 1) {
                return new LLMProvider.LLMResponse(
                    "Error: upstream timeout",
                    List.of(),
                    "error"
                );
            }

            secondCallMessages.set(List.copyOf(messages));
            return new LLMProvider.LLMResponse(
                "Recovered response",
                List.of(),
                "end_turn"
            );
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);

        String failed = agent.processDirect("first request", "session-a");
        assertTrue(failed.contains("LLM call failed"));
        assertTrue(failed.contains("upstream timeout"));

        String recovered = agent.processDirect("second request", "session-a");
        assertEquals("Recovered response", recovered);

        List<Message> observed = secondCallMessages.get();
        assertNotNull(observed);
        long assistantMessages = observed.stream()
            .filter(m -> "assistant".equals(m.role()))
            .count();
        assertEquals(0, assistantMessages, "Provider error must not be persisted as assistant content");
    }

    @Test
    void execToolCallHonorsWorkspacePolicyDenial(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        Path policyDir = tempDir.resolve(".jclaw");
        Files.createDirectories(policyDir);
        String command = isWindows() ? "cmd /c echo hi" : "echo hi";
        Files.writeString(policyDir.resolve("policy.json"), """
            {
              "shell": {
                "allow": ["echo"],
                "deny": ["echo"]
              }
            }
            """);

        LLMProvider provider = new LLMProvider() {
            private int calls = 0;

            @Override
            public LLMResponse generate(List<Message> messages, List<Tool> tools) {
                calls++;
                if (calls == 1) {
                    return new LLMResponse(
                        "Trying exec",
                        List.of(new ToolCall("call-1", "exec", Map.of("command", command))),
                        "tool_calls"
                    );
                }
                return new LLMResponse("Observed: " + messages.getLast().content(), List.of(), "end_turn");
            }
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        String response = agent.processDirect("run echo", "session-a");

        assertTrue(response.toLowerCase().contains("policy"));
        assertTrue(response.toLowerCase().contains("blocked"));
    }

    @Test
    void processDirectHonorsCancelledContext(@TempDir Path tempDir) {
        Config config = ConfigLoader.createDefault();
        LLMProvider provider = (messages, tools) -> new LLMProvider.LLMResponse(
            "This should not run",
            List.of(),
            "end_turn"
        );

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        ExecutionContext context = ExecutionContext.cancellable();
        context.cancel("unit-test cancellation");

        String response = agent.processDirect("hello", "test-session", context);

        assertTrue(response.toLowerCase().contains("cancel"));
        assertTrue(response.contains("unit-test cancellation"));
    }

    @Test
    void processDirectCapturesMemorableUserInputIntoStructuredMemory(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        LLMProvider provider = (messages, tools) -> new LLMProvider.LLMResponse(
            "Understood.",
            List.of(),
            "end_turn"
        );

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        String response = agent.processDirect("Remember that I prefer concise responses.", "session-a");

        assertEquals("Understood.", response);
        StructuredMemoryStore store = new StructuredMemoryStore(tempDir.toString());
        assertTrue(store.topItems(10).stream().anyMatch(item ->
            item.category().equals("preferences")
                && item.content().contains("prefer concise responses")
        ));
    }

    @Test
    void processDirectStagesCandidateMemoryWithSourceSession(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        LLMProvider provider = (messages, tools) -> new LLMProvider.LLMResponse(
            "Understood.",
            List.of(),
            "end_turn"
        );

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        String response = agent.processDirect("We usually put gateway docs under docs/gateway.", "session-a");

        assertEquals("Understood.", response);
        CandidateMemoryStore store = new CandidateMemoryStore(tempDir.toString());
        assertEquals(1, store.list(10).size());
        assertEquals("session-a", store.list(10).getFirst().sourceSession());
    }

    @Test
    void processDirectIgnoresTransientInstructionForTieredMemory(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        LLMProvider provider = (messages, tools) -> new LLMProvider.LLMResponse(
            "Understood.",
            List.of(),
            "end_turn"
        );

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        String response = agent.processDirect("Use git status before making changes.", "session-a");

        assertEquals("Understood.", response);
        StructuredMemoryStore durable = new StructuredMemoryStore(tempDir.toString());
        CandidateMemoryStore candidates = new CandidateMemoryStore(tempDir.toString());
        assertEquals(0, durable.topItems(10).size());
        assertEquals(0, candidates.list(10).size());
    }

    @Test
    void readingSkillFileDoesNotActivateRuntimeCapabilities(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        Path skillDir = tempDir.resolve("skills").resolve("weather");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("SKILL.md"), """
            ---
            name: weather
            description: Weather helper
            capabilities:
              - read
            ---
            Read weather files before responding.
            """);

        LLMProvider provider = new LLMProvider() {
            private int calls = 0;

            @Override
            public LLMResponse generate(List<Message> messages, List<Tool> tools) {
                calls++;
                if (calls == 1) {
                    return new LLMResponse(
                        "Reading skill",
                        List.of(new ToolCall("call-1", "read_file", Map.of("path", "skills/weather/SKILL.md"))),
                        "tool_calls"
                    );
                }
                if (calls == 2) {
                    return new LLMResponse(
                        "Trying exec anyway",
                        List.of(new ToolCall("call-2", "exec", Map.of("command", isWindows() ? "cmd /c echo hi" : "echo hi"))),
                        "tool_calls"
                    );
                }
                return new LLMResponse("Observed: " + messages.getLast().content(), List.of(), "end_turn");
            }
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        String response = agent.processDirect("use the weather skill", "session-a");

        assertFalse(response.contains("active skill capabilities"));
        assertTrue(response.toLowerCase().contains("hi"));
    }

    @Test
    void readingSkillFileDoesNotCreateConsumableSkillScope(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        Path skillDir = tempDir.resolve("skills").resolve("ops");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("manifest.json"), """
            {
              "name": "ops",
              "description": "Operations helper",
              "version": "1.0.0",
              "capabilities": ["shell"]
            }
            """);
        Files.writeString(skillDir.resolve("SKILL.md"), """
            ---
            name: ops
            description: Operations helper
            ---
            Use shell commands carefully.
            """);

        LLMProvider provider = new LLMProvider() {
            private int calls = 0;

            @Override
            public LLMResponse generate(List<Message> messages, List<Tool> tools) {
                calls++;
                if (calls == 1) {
                    return new LLMResponse(
                        "Reading skill",
                        List.of(new ToolCall("call-1", "read_file", Map.of("path", "skills/ops/SKILL.md"))),
                        "tool_calls"
                    );
                }
                if (calls == 2) {
                    return new LLMResponse(
                        "First exec",
                        List.of(new ToolCall("call-2", "exec", Map.of("command", isWindows() ? "cmd /c echo hi" : "echo hi"))),
                        "tool_calls"
                    );
                }
                if (calls == 3) {
                    if (!messages.getLast().content().toLowerCase().contains("hi")) {
                        return new LLMResponse("first exec failed", List.of(), "end_turn");
                    }
                    return new LLMResponse(
                        "Second exec should be blocked",
                        List.of(new ToolCall("call-3", "exec", Map.of("command", isWindows() ? "cmd /c echo again" : "echo again"))),
                        "tool_calls"
                    );
                }
                return new LLMResponse("Observed: " + messages.getLast().content(), List.of(), "end_turn");
            }
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        String response = agent.processDirect("use the ops skill", "session-a");

        assertFalse(response.contains("first exec failed"));
        assertTrue(response.toLowerCase().contains("again"));
    }

    @Test
    void useSkillActivatesRuntimeCapabilitiesForNextToolCall(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        Path skillDir = tempDir.resolve("skills").resolve("ops");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("manifest.json"), """
            {
              "name": "ops",
              "description": "Operations helper",
              "version": "1.0.0",
              "capabilities": ["shell"]
            }
            """);
        Files.writeString(skillDir.resolve("SKILL.md"), "Run operations carefully.");

        LLMProvider provider = new LLMProvider() {
            private int calls = 0;

            @Override
            public LLMResponse generate(List<Message> messages, List<Tool> tools) {
                calls++;
                if (calls == 1) {
                    return new LLMResponse(
                        "Activating skill",
                        List.of(new ToolCall("call-1", "use_skill", Map.of("skill", "ops"))),
                        "tool_calls"
                    );
                }
                if (calls == 2) {
                    return new LLMResponse(
                        "Exec now",
                        List.of(new ToolCall("call-2", "exec", Map.of("command", isWindows() ? "cmd /c echo hi" : "echo hi"))),
                        "tool_calls"
                    );
                }
                return new LLMResponse("Observed: " + messages.getLast().content(), List.of(), "end_turn");
            }
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        String response = agent.processDirect("use the ops skill", "session-a");

        assertFalse(response.contains("active skill capabilities"));
        assertTrue(response.toLowerCase().contains("hi"));
    }

    @Test
    void useSkillScopePersistsAcrossMultiStepToolCalls(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        Path skillDir = tempDir.resolve("skills").resolve("ops");
        Files.createDirectories(skillDir);
        Files.writeString(skillDir.resolve("manifest.json"), """
            {
              "name": "ops",
              "description": "Operations helper",
              "version": "1.0.0",
              "capabilities": ["shell"]
            }
            """);
        Files.writeString(skillDir.resolve("SKILL.md"), "Run operations carefully.");

        LLMProvider provider = new LLMProvider() {
            private int calls = 0;

            @Override
            public LLMResponse generate(List<Message> messages, List<Tool> tools) {
                calls++;
                if (calls == 1) {
                    return new LLMResponse(
                        "Activating skill",
                        List.of(new ToolCall("call-1", "use_skill", Map.of("skill", "ops"))),
                        "tool_calls"
                    );
                }
                if (calls == 2) {
                    return new LLMResponse(
                        "First exec",
                        List.of(new ToolCall("call-2", "exec", Map.of("command", isWindows() ? "cmd /c echo hi" : "echo hi"))),
                        "tool_calls"
                    );
                }
                if (calls == 3) {
                    return new LLMResponse(
                        "Second exec should still be allowed",
                        List.of(new ToolCall("call-3", "exec", Map.of("command", isWindows() ? "cmd /c echo again" : "echo again"))),
                        "tool_calls"
                    );
                }
                return new LLMResponse("Observed: " + messages.getLast().content(), List.of(), "end_turn");
            }
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        String response = agent.processDirect("use the ops skill", "session-a");

        assertFalse(response.contains("active skill capabilities"));
        assertTrue(response.toLowerCase().contains("again"));
    }

    @Test
    void useSkillActivationReplacesPreviousSkillScope(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        Path opsDir = tempDir.resolve("skills").resolve("ops");
        Files.createDirectories(opsDir);
        Files.writeString(opsDir.resolve("manifest.json"), """
            {
              "name": "ops",
              "description": "Operations helper",
              "version": "1.0.0",
              "capabilities": ["shell"]
            }
            """);
        Files.writeString(opsDir.resolve("SKILL.md"), "Run operations carefully.");

        Path docsDir = tempDir.resolve("skills").resolve("docs");
        Files.createDirectories(docsDir);
        Files.writeString(docsDir.resolve("manifest.json"), """
            {
              "name": "docs",
              "description": "Docs helper",
              "version": "1.0.0",
              "capabilities": ["read"]
            }
            """);
        Files.writeString(docsDir.resolve("SKILL.md"), "Read docs carefully.");

        LLMProvider provider = new LLMProvider() {
            private int calls = 0;

            @Override
            public LLMResponse generate(List<Message> messages, List<Tool> tools) {
                calls++;
                if (calls == 1) {
                    return new LLMResponse(
                        "Activating ops",
                        List.of(new ToolCall("call-1", "use_skill", Map.of("skill", "ops"))),
                        "tool_calls"
                    );
                }
                if (calls == 2) {
                    return new LLMResponse(
                        "Switch to docs",
                        List.of(new ToolCall("call-2", "use_skill", Map.of("skill", "docs"))),
                        "tool_calls"
                    );
                }
                if (calls == 3) {
                    return new LLMResponse(
                        "Exec should now be blocked",
                        List.of(new ToolCall("call-3", "exec", Map.of("command", isWindows() ? "cmd /c echo hi" : "echo hi"))),
                        "tool_calls"
                    );
                }
                return new LLMResponse("Observed: " + messages.getLast().content(), List.of(), "end_turn");
            }
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        String response = agent.processDirect("switch skills", "session-a");

        assertTrue(response.contains("active skill capabilities"));
        assertTrue(response.contains("shell"));
    }

    @Test
    void clearSkillRemovesActiveSkillScopeBeforeLaterToolCall(@TempDir Path tempDir) throws Exception {
        Config config = ConfigLoader.createDefault();
        Path opsDir = tempDir.resolve("skills").resolve("ops");
        Files.createDirectories(opsDir);
        Files.writeString(opsDir.resolve("manifest.json"), """
            {
              "name": "ops",
              "description": "Operations helper",
              "version": "1.0.0",
              "capabilities": ["shell"]
            }
            """);
        Files.writeString(opsDir.resolve("SKILL.md"), "Run operations carefully.");

        LLMProvider provider = new LLMProvider() {
            private int calls = 0;

            @Override
            public LLMResponse generate(List<Message> messages, List<Tool> tools) {
                calls++;
                if (calls == 1) {
                    return new LLMResponse(
                        "Activate ops",
                        List.of(new ToolCall("call-1", "use_skill", Map.of("skill", "ops"))),
                        "tool_calls"
                    );
                }
                if (calls == 2) {
                    return new LLMResponse(
                        "Clear skill",
                        List.of(new ToolCall("call-2", "clear_skill", Map.of())),
                        "tool_calls"
                    );
                }
                if (calls == 3) {
                    return new LLMResponse(
                        "Exec should now be unrestricted by skill gating",
                        List.of(new ToolCall("call-3", "exec", Map.of("command", isWindows() ? "cmd /c echo hi" : "echo hi"))),
                        "tool_calls"
                    );
                }
                return new LLMResponse("Observed: " + messages.getLast().content(), List.of(), "end_turn");
            }
        };

        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        String response = agent.processDirect("activate then clear", "session-a");

        assertFalse(response.contains("active skill capabilities"));
        assertTrue(response.toLowerCase().contains("hi"));
    }

    private Tool createMockTool(String name, List<String> executionLog) {
        return new Tool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return "Mock tool " + name;
            }

            @Override
            public Map<String, Object> parameters() {
                return Map.of("type", "object");
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                executionLog.add(name);
                return ToolResult.success(name + " executed");
            }
        };
    }

    private static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase().contains("win");
    }
}
