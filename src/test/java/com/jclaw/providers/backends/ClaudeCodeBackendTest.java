package com.jclaw.providers.backends;

import com.jclaw.providers.backends.process.ProcessRunner;
import com.jclaw.providers.common.ProviderRequest;
import com.jclaw.providers.common.ProviderResponse;
import com.jclaw.providers.common.ToolCall;
import com.jclaw.runtime.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClaudeCodeBackendTest {

    @Test
    void excludesDangerousPermissionByDefault() throws Exception {
        RecordingRunner runner = new RecordingRunner();
        runner.result = new ProcessRunner.ProcessResult(
            0,
            "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"ok\",\"session_id\":\"s1\"}",
            ""
        );
        ClaudeCodeBackendGenerator backend = new ClaudeCodeBackendGenerator("claude-bin", "/tmp/workspace", false, runner);

        backend.generate(requestWithSystemPromptAndTools("claude-sonnet-4"), ExecutionContext.none());

        assertEquals("claude-bin", runner.command);
        assertNotNull(runner.args);
        assertTrue(runner.args.contains("-p"));
        assertTrue(runner.args.contains("--output-format"));
        assertTrue(runner.args.contains("json"));
        assertFalse(runner.args.contains("--dangerously-skip-permissions"));
        assertTrue(runner.args.contains("--no-chrome"));
        assertTrue(runner.args.contains("--system-prompt"));
        assertTrue(runner.args.contains("--model"));
        assertTrue(runner.args.contains("claude-sonnet-4"));
        assertEquals("-", runner.args.getLast());
        assertEquals("/tmp/workspace", runner.workingDirectory);
        assertEquals("Read README.md", runner.stdin);
    }

    @Test
    void includesDangerousPermissionWhenEnabled() throws Exception {
        RecordingRunner runner = new RecordingRunner();
        runner.result = new ProcessRunner.ProcessResult(
            0,
            "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"ok\",\"session_id\":\"s1\"}",
            ""
        );
        ClaudeCodeBackendGenerator backend = new ClaudeCodeBackendGenerator("claude-bin", "/tmp/workspace", true, runner);

        backend.generate(requestWithSystemPromptAndTools("claude-sonnet-4"), ExecutionContext.none());

        assertTrue(runner.args.contains("--dangerously-skip-permissions"));
    }

    @Test
    void skipsModelFlagForClaudeCodeModel() throws Exception {
        RecordingRunner runner = new RecordingRunner();
        runner.result = new ProcessRunner.ProcessResult(
            0,
            "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"ok\",\"session_id\":\"s1\"}",
            ""
        );
        ClaudeCodeBackendGenerator backend = new ClaudeCodeBackendGenerator("claude", "/tmp/workspace", false, runner);

        backend.generate(requestWithSystemPromptAndTools("claude-code"), ExecutionContext.none());

        assertFalse(runner.args.contains("--model"));
    }

    @Test
    void parsesResponseAndExtractsToolCalls() throws Exception {
        RecordingRunner runner = new RecordingRunner();
        runner.result = new ProcessRunner.ProcessResult(
            0,
            """
            {"type":"result","subtype":"success","is_error":false,"result":"Checking weather.\\n{\\"tool_calls\\":[{\\"id\\":\\"call_1\\",\\"type\\":\\"function\\",\\"function\\":{\\"name\\":\\"get_weather\\",\\"arguments\\":\\"{\\\\\\"city\\\\\\":\\\\\\"SF\\\\\\"}\\"}}]}","session_id":"s1"}
            """,
            ""
        );
        ClaudeCodeBackendGenerator backend = new ClaudeCodeBackendGenerator("claude", "/tmp/workspace", false, runner);

        ProviderResponse response = backend.generate(requestWithSystemPromptAndTools("claude-sonnet"), ExecutionContext.none());

        assertEquals("tool_calls", response.stopReason());
        assertEquals("Checking weather.", response.content());
        assertEquals(1, response.toolCalls().size());
        ToolCall call = response.toolCalls().getFirst();
        assertEquals("call_1", call.id());
        assertEquals("get_weather", call.name());
        assertEquals("SF", call.arguments().get("city"));
    }

    @Test
    void handlesToolCallArgumentsContainingBraces() throws Exception {
        RecordingRunner runner = new RecordingRunner();
        runner.result = new ProcessRunner.ProcessResult(
            0,
            "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"Check braces.\\\\n{\\\"tool_calls\\\":[{\\\"id\\\":\\\"call_1\\\",\\\"type\\\":\\\"function\\\",\\\"function\\\":{\\\"name\\\":\\\"read_file\\\",\\\"arguments\\\":\\\"{\\\\\\\"path\\\\\\\":\\\\\\\"/tmp/{repo}/x\\\\\\\"}\\\"}}]}\",\"session_id\":\"s1\"}",
            ""
        );
        ClaudeCodeBackendGenerator backend = new ClaudeCodeBackendGenerator("claude", "/tmp/workspace", false, runner);

        ProviderResponse response = backend.generate(requestWithSystemPromptAndTools("claude-sonnet"), ExecutionContext.none());

        assertEquals("tool_calls", response.stopReason());
        assertEquals("Check braces.", response.content());
        assertEquals(1, response.toolCalls().size());
        ToolCall call = response.toolCalls().getFirst();
        assertEquals("call_1", call.id());
        assertEquals("read_file", call.name());
        assertEquals("/tmp/{repo}/x", call.arguments().get("path"));
    }

    @Test
    void mapsNonZeroExitAndStderrToError() {
        RecordingRunner runner = new RecordingRunner();
        runner.result = new ProcessRunner.ProcessResult(1, "", "rate limited");
        ClaudeCodeBackendGenerator backend = new ClaudeCodeBackendGenerator("claude", "/tmp/workspace", false, runner);

        RuntimeException error = assertThrows(
            RuntimeException.class,
            () -> backend.generate(requestWithSystemPromptAndTools("claude-sonnet"), ExecutionContext.none())
        );

        assertTrue(error.getMessage().contains("rate limited"));
    }

    @Test
    void supportsCancellationViaExecutionContext() {
        RecordingRunner runner = new RecordingRunner();
        runner.throwOnRun = context -> {
            while (true) {
                context.throwIfCancelled();
                Thread.sleep(5);
            }
        };
        ClaudeCodeBackendGenerator backend = new ClaudeCodeBackendGenerator("claude", "/tmp/workspace", false, runner);
        ExecutionContext context = ExecutionContext.withTimeout(Duration.ofMillis(30));

        assertThrows(
            CancellationException.class,
            () -> backend.generate(requestWithSystemPromptAndTools("claude-sonnet"), context)
        );
    }

    private static ProviderRequest requestWithSystemPromptAndTools(String model) {
        List<ProviderRequest.RequestMessage> messages = List.of(
            new ProviderRequest.RequestMessage("system", "You are concise", List.of(), null),
            new ProviderRequest.RequestMessage("user", "Read README.md", List.of(), null)
        );
        List<ProviderRequest.RequestTool> tools = List.of(
            new ProviderRequest.RequestTool(
                "read_file",
                "Read file content",
                Map.of(
                    "type", "object",
                    "properties", Map.of("path", Map.of("type", "string"))
                )
            )
        );
        return new ProviderRequest(messages, tools, model, Map.of());
    }

    private interface ThrowingAction {
        void run(ExecutionContext context) throws Exception;
    }

    private static final class RecordingRunner implements ProcessRunner {
        private String command;
        private List<String> args = new ArrayList<>();
        private String stdin;
        private String workingDirectory;
        private ProcessResult result = new ProcessResult(0, "", "");
        private ThrowingAction throwOnRun;

        @Override
        public ProcessResult run(
            String command,
            List<String> args,
            String stdin,
            String workingDirectory,
            ExecutionContext context
        ) throws Exception {
            this.command = command;
            this.args = new ArrayList<>(args);
            this.stdin = stdin;
            this.workingDirectory = workingDirectory;
            if (throwOnRun != null) {
                throwOnRun.run(context);
            }
            return result;
        }
    }
}
