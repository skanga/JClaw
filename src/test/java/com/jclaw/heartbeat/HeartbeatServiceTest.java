package com.jclaw.heartbeat;

import com.jclaw.cli.GatewayCommand;
import com.jclaw.agent.AgentLoop;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.jclaw.providers.LLMProvider;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.state.StateManager;
import com.jclaw.tools.ToolResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class HeartbeatServiceTest {
    @Test
    void testHeartbeatServiceCreation(@TempDir Path tempDir) {
        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            (prompt, channel, chatId) -> ToolResult.silent("HEARTBEAT_OK")
        );
        assertNotNull(service);
    }

    @Test
    void testHeartbeatServiceStartStop(@TempDir Path tempDir) throws Exception {
        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            (prompt, channel, chatId) -> ToolResult.silent("HEARTBEAT_OK")
        );

        service.start();
        assertTrue(service.isRunning());

        service.stop();
        assertFalse(service.isRunning());
    }

    @Test
    void testHeartbeatExecution(@TempDir Path tempDir) throws Exception {
        // Create HEARTBEAT.md
        Path heartbeatFile = tempDir.resolve("HEARTBEAT.md");
        Files.writeString(heartbeatFile, "Check system status");

        AtomicInteger callCount = new AtomicInteger(0);
        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            (prompt, channel, chatId) -> {
                callCount.incrementAndGet();
                assertTrue(prompt.contains("Check system status"));
                return ToolResult.user("OK");
            }
        );

        service.executeHeartbeat();
        assertEquals(1, callCount.get());
    }

    @Test
    void testExecuteHeartbeatNoOpWhenStopped(@TempDir Path tempDir) throws Exception {
        Path heartbeatFile = tempDir.resolve("HEARTBEAT.md");
        Files.writeString(heartbeatFile, "Check system status");

        AtomicInteger callCount = new AtomicInteger(0);
        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            (prompt, channel, chatId) -> {
                callCount.incrementAndGet();
                return ToolResult.user("OK");
            }
        );
        service.start();
        service.stop();
        service.executeHeartbeat();

        assertEquals(0, callCount.get());
    }

    @Test
    void testHeartbeatDisabled(@TempDir Path tempDir) {
        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            false,
            (prompt, channel, chatId) -> ToolResult.silent("HEARTBEAT_OK")
        );

        service.start();
        assertFalse(service.isRunning());
    }

    @Test
    void testHeartbeatAsyncResultDoesNotPublish(@TempDir Path tempDir) throws Exception {
        Path heartbeatFile = tempDir.resolve("HEARTBEAT.md");
        Files.writeString(heartbeatFile, "Check background tasks");

        MessageBus bus = new MessageBus();
        StateManager state = new StateManager(tempDir.toString());
        state.setLastChannel("telegram");
        state.setLastChatID("123456");

        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            (prompt, channel, chatId) -> ToolResult.async("Background task started")
        );
        service.setMessageBus(bus);
        service.setStateManager(state);

        service.executeHeartbeat();

        OutboundMessage outbound = bus.subscribeOutbound(200, TimeUnit.MILLISECONDS);
        assertNull(outbound);
    }

    @Test
    void testGatewayHeartbeatResponseHeartBeatOkIsSilent(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("HEARTBEAT.md"), "Check alerts");

        LLMProvider provider = (messages, tools) ->
            new LLMProvider.LLMResponse("HEARTBEAT_OK", List.of(), "end_turn");

        Config config = configForWorkspace(tempDir);
        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        MessageBus bus = new MessageBus();
        StateManager state = new StateManager(tempDir.toString());
        state.setLastChannel("telegram");
        state.setLastChatID("123");

        HeartbeatService heartbeat = GatewayCommand.createGatewayHeartbeatService(
            agent,
            bus,
            state,
            config,
            ExecutionContext.none()
        );

        heartbeat.executeHeartbeat();

        OutboundMessage outbound = bus.subscribeOutbound(200, TimeUnit.MILLISECONDS);
        assertNull(outbound, "Heartbeat handler responses are now silent to match Go semantics");
        bus.close();
    }

    @Test
    void testGatewayHeartbeatResponseWhitespaceIsSilent(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("HEARTBEAT.md"), "Check alerts");

        LLMProvider provider = (messages, tools) ->
            new LLMProvider.LLMResponse("   ", List.of(), "end_turn");

        Config config = configForWorkspace(tempDir);
        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        MessageBus bus = new MessageBus();
        StateManager state = new StateManager(tempDir.toString());
        state.setLastChannel("telegram");
        state.setLastChatID("123");

        HeartbeatService heartbeat = GatewayCommand.createGatewayHeartbeatService(
            agent,
            bus,
            state,
            config,
            ExecutionContext.none()
        );

        heartbeat.executeHeartbeat();

        OutboundMessage outbound = bus.subscribeOutbound(200, TimeUnit.MILLISECONDS);
        assertNull(outbound, "Whitespace heartbeat responses should be treated as silent");
        bus.close();
    }

    @Test
    void testGatewayHeartbeatResponseNullIsSilent(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("HEARTBEAT.md"), "Check alerts");

        LLMProvider provider = (messages, tools) ->
            new LLMProvider.LLMResponse(null, List.of(), "end_turn");

        Config config = configForWorkspace(tempDir);
        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        MessageBus bus = new MessageBus();
        StateManager state = new StateManager(tempDir.toString());
        state.setLastChannel("telegram");
        state.setLastChatID("123");

        HeartbeatService heartbeat = GatewayCommand.createGatewayHeartbeatService(
            agent,
            bus,
            state,
            configForWorkspace(tempDir),
            ExecutionContext.none()
        );

        heartbeat.executeHeartbeat();

        OutboundMessage outbound = bus.subscribeOutbound(500, TimeUnit.MILLISECONDS);
        assertNull(outbound, "A null heartbeat response should be silent");
        bus.close();
    }

    @Test
    void testGatewayHeartbeatResponseNonOkTextIsDelivered(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("HEARTBEAT.md"), "Check alerts");

        LLMProvider provider = (messages, tools) ->
            new LLMProvider.LLMResponse("Please review pending alerts", List.of(), "end_turn");

        Config config = configForWorkspace(tempDir);
        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        MessageBus bus = new MessageBus();
        StateManager state = new StateManager(tempDir.toString());
        state.setLastChannel("telegram");
        state.setLastChatID("123");

        HeartbeatService heartbeat = GatewayCommand.createGatewayHeartbeatService(
            agent,
            bus,
            state,
            config,
            ExecutionContext.none()
        );

        heartbeat.executeHeartbeat();

        OutboundMessage outbound = bus.subscribeOutbound(500, TimeUnit.MILLISECONDS);
        assertNotNull(outbound, "Non-HEARTBEAT_OK responses should be surfaced through outbound messages");
        assertTrue(
            outbound.content().contains("Please review pending alerts"),
            "Heartbeat response should be forwarded to user"
        );
        bus.close();
    }

    @Test
    void testHeartbeatExecutionCreatesDefaultTemplateWhenFileMissing(@TempDir Path tempDir) throws Exception {
        Path heartbeatPath = tempDir.resolve("HEARTBEAT.md");
        assertFalse(Files.exists(heartbeatPath));

        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            (prompt, channel, chatId) -> ToolResult.silent("HEARTBEAT_OK")
        );

        withMutedHeartbeatServiceLogs(service::executeHeartbeat);

        assertTrue(Files.exists(heartbeatPath));
        assertTrue(Files.readString(heartbeatPath).contains("## Instructions"));
    }

    @Test
    void testHeartbeatExecutionErrorResultDoesNotPublish(@TempDir Path tempDir) throws Exception {
        Path heartbeatPath = tempDir.resolve("HEARTBEAT.md");
        assertDoesNotThrow(() -> Files.writeString(heartbeatPath, "Check alerts"));

        MessageBus bus = new MessageBus();
        StateManager state = new StateManager(tempDir.toString());
        state.setLastChannel("telegram");
        state.setLastChatID("123");
        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            (prompt, channel, chatId) -> ToolResult.error("processing failed", new RuntimeException("boom"))
        );
        service.setMessageBus(bus);
        service.setStateManager(state);

        assertDoesNotThrow(() -> withMutedHeartbeatServiceLogs(service::executeHeartbeat));

        OutboundMessage outbound = bus.subscribeOutbound(200, TimeUnit.MILLISECONDS);
        assertNull(outbound);
    }

    @Test
    void testHeartbeatExecutionSkipsDeliveryWhenOutboundQueueIsFull(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("HEARTBEAT.md"), "Check status");

        MessageBus bus = new MessageBus(1);
        StateManager state = new StateManager(tempDir.toString());
        state.setLastChannel("telegram");
        state.setLastChatID("123");

        assertTrue(
            bus.publishOutbound(new OutboundMessage("telegram", "123", "preexisting", null)),
            "Preloaded outbound message should be queued"
        );

        HeartbeatService service = new HeartbeatService(
            tempDir.toString(),
            5,
            true,
            (prompt, channel, chatId) -> ToolResult.user("Review status now")
        );
        service.setMessageBus(bus);
        service.setStateManager(state);

        service.executeHeartbeat();

        OutboundMessage first = bus.subscribeOutbound(200, TimeUnit.MILLISECONDS);
        assertNotNull(first);
        assertEquals("preexisting", first.content());
        assertNull(bus.subscribeOutbound(200, TimeUnit.MILLISECONDS));
        bus.close();
    }

    @Test
    void testHeartbeatHandlerUsesNoHistoryPath(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("HEARTBEAT.md"), "Check alerts");

        List<List<Message>> providerCalls = Collections.synchronizedList(new ArrayList<>());
        LLMProvider provider = (messages, tools) -> {
            providerCalls.add(new ArrayList<>(messages));
            return new LLMProvider.LLMResponse("HEARTBEAT_OK", List.of(), "end_turn");
        };

        Config config = configForWorkspace(tempDir);
        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        MessageBus bus = new MessageBus();
        StateManager state = new StateManager(tempDir.toString());
        state.setLastChannel("telegram");
        state.setLastChatID("123");

        HeartbeatService heartbeat = GatewayCommand.createGatewayHeartbeatService(
                agent,
                bus,
                state,
                config,
                ExecutionContext.none()
        );
        heartbeat.executeHeartbeat();
        heartbeat.executeHeartbeat();

        assertEquals(2, providerCalls.size());
        for (List<Message> call : providerCalls) {
            long userCount = call.stream().filter(m -> "user".equals(m.role())).count();
            assertEquals(1L, userCount, "Heartbeat calls must not include prior session history");
        }

        bus.close();
    }

    private static Config configForWorkspace(Path workspace) {
        return Config.createDefault()
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    workspace.toString(),
                    true,
                    "openai",
                    "test-model",
                    2048,
                    0.7,
                    10
                )
            ))
            .withGateway(new Config.GatewayConfig("127.0.0.1", 0))
            .withHeartbeat(new Config.HeartbeatConfig(true, 5));
    }

    private static void withMutedHeartbeatServiceLogs(CheckedRunnable runnable) throws Exception {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        PrintStream mutedOutput = new PrintStream(sink);
        System.setOut(mutedOutput);
        System.setErr(mutedOutput);

        try {
            runnable.run();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
            mutedOutput.close();
        }
    }

    @FunctionalInterface
    private interface CheckedRunnable {
        void run() throws Exception;
    }
}




