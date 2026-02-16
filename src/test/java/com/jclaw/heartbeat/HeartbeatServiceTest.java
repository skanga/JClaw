package com.jclaw.heartbeat;

import com.jclaw.Main;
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

import java.lang.reflect.Method;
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

        Method factory = Main.class.getDeclaredMethod(
                "createGatewayHeartbeatService",
                AgentLoop.class,
                MessageBus.class,
                StateManager.class,
                Config.class,
                ExecutionContext.class
        );
        factory.setAccessible(true);

        HeartbeatService heartbeat = (HeartbeatService) factory.invoke(
                null,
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
        return new Config(
                new Config.AgentsConfig(
                        new Config.AgentDefaults(
                                workspace.toString(),
                                true,
                                "openai",
                                "test-model",
                                2048,
                                0.7,
                                10
                        )
                ),
                null,
                null,
                new Config.GatewayConfig("127.0.0.1", 0),
                null,
                new Config.HeartbeatConfig(true, 5),
                null
        );
    }
}
