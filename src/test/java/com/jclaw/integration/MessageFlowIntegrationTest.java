package com.jclaw.integration;

import com.jclaw.agent.AgentLoop;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.cli.GatewayCommand;
import com.jclaw.channels.ChannelManager;
import com.jclaw.config.Config;
import com.jclaw.cron.CronService;
import com.jclaw.gateway.GatewayService;
import com.jclaw.heartbeat.HeartbeatService;
import com.jclaw.providers.LLMProvider;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.state.StateManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageFlowIntegrationTest {

    @Test
    void endToEndWebsocketMessageFlow(@TempDir Path tempDir) throws Exception {
        Config base = Config.createDefault();
        Config config = base
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    tempDir.toString(),
                    true,
                    "anthropic",
                    "claude-3-5-sonnet-20241022",
                    8192,
                    0.7,
                    20
                )
            ))
            .withAudit(new Config.AuditConfig(false, ".jclaw/tool-audit.jsonl", 5_000_000L))
            .withGateway(new Config.GatewayConfig("127.0.0.1", 0, base.gateway().auth(), base.gateway().rateLimit()));

        config = withTestPort(config);

        AtomicBoolean providerCalled = new AtomicBoolean(false);
        LLMProvider provider = (messages, tools) -> {
            providerCalled.set(true);
            return new LLMProvider.LLMResponse("I got the full message flow", List.of(), "end_turn");
        };

        MessageBus bus = new MessageBus();
        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        StateManager stateManager = new StateManager(tempDir.toString());
        GatewayService gateway = new GatewayService(config, bus);
        ChannelManager channels = new ChannelManager(config, bus);
        AtomicBoolean running = new AtomicBoolean(true);

        Object inboundLoop = null;
        Object outboundLoop = null;
        WebSocket websocket = null;

        try {
            inboundLoop = invokeStartInboundLoop(
                agent,
                bus,
                stateManager,
                running,
                ExecutionContext.cancellable(),
                gateway
            );

            outboundLoop = invokeStartOutboundLoop(
                gateway,
                channels,
                bus,
                running
            );

            gateway.start();

            LinkedBlockingQueue<String> messages = new LinkedBlockingQueue<>();
            CollectingWebSocketListener listener = new CollectingWebSocketListener(messages);
            websocket = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + gateway.getPort() + "/ws"), listener)
                .get(2, TimeUnit.SECONDS);

            String welcome = messages.poll(2, TimeUnit.SECONDS);
            assertNotNull(welcome);
            assertTrue(welcome.toLowerCase(Locale.ROOT).contains("\"type\":\"welcome\""));

            websocket.sendText(
                "{\"type\":\"message\",\"session\":\"full-flow\",\"message\":\"Hello full flow\"}",
                true
            ).get(1, TimeUnit.SECONDS);

            String response = messages.poll(3, TimeUnit.SECONDS);
            assertNotNull(response);
            assertTrue(response.toLowerCase(Locale.ROOT).contains("\"type\":\"response\""));
            assertTrue(response.contains("I got the full message flow"));
            assertTrue(providerCalled.get());

            assertEquals("websocket", stateManager.getLastChannel());
            assertNotNull(stateManager.getLastChatID());
        } finally {
            if (websocket != null) {
                try {
                    websocket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(1, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    // best effort cleanup
                }
            }

            if (running != null) {
                running.set(false);
            }

            if (inboundLoop != null) {
                invokeAwaitLoopTermination(inboundLoop, "inbound");
            }
            if (outboundLoop != null) {
                invokeAwaitLoopTermination(outboundLoop, "outbound");
            }

            if (gateway != null && gateway.isRunning()) {
                gateway.stop();
            }

            bus.close();
        }
    }

    @Test
    void endToEndHttpMessageFlow(@TempDir Path tempDir) throws Exception {
        Config base = Config.createDefault();
        Config config = base
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    tempDir.toString(),
                    true,
                    "anthropic",
                    "claude-3-5-sonnet-20241022",
                    8192,
                    0.7,
                    20
                )
            ))
            .withAudit(new Config.AuditConfig(false, ".jclaw/tool-audit.jsonl", 5_000_000L))
            .withHeartbeat(new Config.HeartbeatConfig(false, 30))
            .withGateway(new Config.GatewayConfig("127.0.0.1", 0, base.gateway().auth(), base.gateway().rateLimit()));

        config = withTestPort(config);

        AtomicBoolean providerCalled = new AtomicBoolean(false);
        LLMProvider provider = (messages, tools) -> {
            providerCalled.set(true);
            return new LLMProvider.LLMResponse("HTTP response payload", List.of(), "end_turn");
        };

        MessageBus bus = new MessageBus();
        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        StateManager stateManager = new StateManager(tempDir.toString());
        GatewayService gateway = new GatewayService(config, bus);
        AtomicBoolean running = new AtomicBoolean(true);

        Object inboundLoop = null;

        try {
            inboundLoop = invokeStartInboundLoop(
                agent,
                bus,
                stateManager,
                running,
                ExecutionContext.cancellable(),
                gateway
            );

            gateway.start();

            HttpClient client = HttpClient.newHttpClient();
            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
                .timeout(Duration.ofSeconds(2))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                    {
                      "message": "Hello over HTTP",
                      "session": "http:full-flow"
                    }
                    """))
                .build();

            HttpResponse<String> httpResponse = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(202, httpResponse.statusCode());
            assertTrue(httpResponse.body().contains("accepted"));

            OutboundMessage outbound = bus.subscribeOutbound(3_000, TimeUnit.MILLISECONDS);
            assertNotNull(outbound);
            assertEquals("http", outbound.channel());
            assertEquals("http:full-flow", outbound.chatId());
            assertEquals("HTTP response payload", outbound.content());

            long responseDeadline = System.currentTimeMillis() + 1_500;
            while (!providerCalled.get() && System.currentTimeMillis() < responseDeadline) {
                Thread.sleep(25);
            }
            assertTrue(providerCalled.get());

            assertEquals("http", stateManager.getLastChannel());
            assertEquals("http:full-flow", stateManager.getLastChatID());
        } finally {
            if (running != null) {
                running.set(false);
            }

            if (inboundLoop != null) {
                invokeAwaitLoopTermination(inboundLoop, "inbound");
            }

            if (gateway != null && gateway.isRunning()) {
                gateway.stop();
            }

            bus.close();
        }
    }

    @Test
    void gatewayLifecycleStartsAndStopsComponents(@TempDir Path tempDir) throws Exception {
        Config base = Config.createDefault();
        Config config = base
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    tempDir.toString(),
                    true,
                    "anthropic",
                    "claude-3-5-sonnet-20241022",
                    8192,
                    0.7,
                    20
                )
            ))
            .withAudit(new Config.AuditConfig(false, ".jclaw/tool-audit.jsonl", 5_000_000L))
            .withHeartbeat(new Config.HeartbeatConfig(false, 30))
            .withGateway(new Config.GatewayConfig("127.0.0.1", 0, base.gateway().auth(), base.gateway().rateLimit()));

        config = withTestPort(config);

        AtomicBoolean providerCalled = new AtomicBoolean(false);
        LLMProvider provider = (messages, tools) -> {
            providerCalled.set(true);
            return new LLMProvider.LLMResponse("lifecycle response", List.of(), "end_turn");
        };

        MessageBus bus = new MessageBus();
        AgentLoop agent = new AgentLoop(tempDir.toString(), config, provider);
        StateManager stateManager = new StateManager(tempDir.toString());
        GatewayService gateway = new GatewayService(config, bus);
        ChannelManager channels = new ChannelManager(config, bus);
        CronService cronService = GatewayCommand.createGatewayCronService(agent, bus, stateManager, config);
        HeartbeatService heartbeatService = GatewayCommand.createGatewayHeartbeatService(
            agent,
            bus,
            stateManager,
            config,
            ExecutionContext.none()
        );
        AtomicBoolean running = new AtomicBoolean(true);

        Object inboundLoop = null;
        Object outboundLoop = null;

        channels.initializeChannels();
        assertEquals(0, channels.getRunningCount());

        try {
            inboundLoop = invokeStartInboundLoop(
                agent,
                bus,
                stateManager,
                running,
                ExecutionContext.cancellable(),
                gateway
            );
            outboundLoop = invokeStartOutboundLoop(
                gateway,
                channels,
                bus,
                running
            );

            gateway.start();
            channels.startAll(ExecutionContext.none());
            cronService.start();
            heartbeatService.start();

            assertTrue(gateway.isRunning());

            bus.publishInbound(new InboundMessage("discord", "user-1", "chat-1", "ping", null, "discord:chat-1", null));
            long deadline = System.currentTimeMillis() + 2_000;
            while (!providerCalled.get() && System.currentTimeMillis() < deadline) {
                Thread.sleep(25);
            }
            assertTrue(providerCalled.get());
            assertTrue(gateway.getPort() > 0);
        } finally {
            if (running != null) {
                running.set(false);
            }

            if (inboundLoop != null) {
                invokeAwaitLoopTermination(inboundLoop, "inbound");
            }
            if (outboundLoop != null) {
                invokeAwaitLoopTermination(outboundLoop, "outbound");
            }
            if (heartbeatService != null) {
                heartbeatService.stop();
            }
            cronService.shutdown();
            if (gateway != null && gateway.isRunning()) {
                gateway.stop();
            }

            assertFalse(gateway.isRunning());
            channels.stopAll(ExecutionContext.none());
            bus.close();
        }
    }

    @Test
    void publicGatewayRequiresAuthByDefault(@TempDir Path tempDir) throws Exception {
        Config base = Config.createDefault();
        Config config = base.withGateway(new Config.GatewayConfig(
            "0.0.0.0",
            base.gateway().port(),
            new Config.GatewayAuth("test-token", "X-API-Key"),
            base.gateway().rateLimit(),
            base.gateway().tls(),
            base.gateway().maxWebSocketConnections(),
            true,
            base.gateway().trustProxy(),
            base.gateway().trustedHops()
        ));
        config = withTestPort(config);

        MessageBus bus = new MessageBus();
        GatewayService gateway = new GatewayService(config, bus);

        try {
            gateway.start();

            HttpClient client = HttpClient.newHttpClient();
            HttpRequest missingToken = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
                .timeout(Duration.ofSeconds(2))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"should fail\"}"))
                .build();

            HttpResponse<String> denied = client.send(missingToken, HttpResponse.BodyHandlers.ofString());
            assertEquals(401, denied.statusCode());
            assertTrue(denied.body().contains("unauthorized"));

            HttpRequest withToken = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + gateway.getPort() + "/agent/message"))
                .timeout(Duration.ofSeconds(2))
                .header("Content-Type", "application/json")
                .header("X-API-Key", "test-token")
                .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"ok\"}"))
                .build();

            HttpResponse<String> allowed = client.send(withToken, HttpResponse.BodyHandlers.ofString());
            assertEquals(202, allowed.statusCode());
            assertTrue(allowed.body().contains("accepted"));
        } finally {
            if (gateway != null && gateway.isRunning()) {
                gateway.stop();
            }
            bus.close();
        }
    }

    private static Object invokeStartInboundLoop(
        AgentLoop agent,
        MessageBus bus,
        StateManager state,
        AtomicBoolean running,
        ExecutionContext lifecycleContext,
        GatewayService gateway
    ) throws Exception {
        Method method = GatewayCommand.class.getDeclaredMethod(
            "startInboundLoop",
            AgentLoop.class,
            MessageBus.class,
            StateManager.class,
            AtomicBoolean.class,
            ExecutionContext.class,
            GatewayService.class
        );
        method.setAccessible(true);
        return method.invoke(null, agent, bus, state, running, lifecycleContext, gateway);
    }

    private static Object invokeStartOutboundLoop(
        GatewayService gateway,
        ChannelManager channels,
        MessageBus bus,
        AtomicBoolean running
    ) throws Exception {
        Method method = GatewayCommand.class.getDeclaredMethod(
            "startOutboundLoop",
            GatewayService.class,
            ChannelManager.class,
            MessageBus.class,
            AtomicBoolean.class
        );
        method.setAccessible(true);
        return method.invoke(null, gateway, channels, bus, running);
    }

    private static void invokeAwaitLoopTermination(Object loopHandle, String label) throws Exception {
        Method method = GatewayCommand.class.getDeclaredMethod(
            "awaitLoopTermination",
            loopHandleClass(),
            String.class
        );
        method.setAccessible(true);
        method.invoke(null, loopHandle, label);
    }

    private static Class<?> loopHandleClass() throws ClassNotFoundException {
        return Class.forName("com.jclaw.cli.GatewayCommand$BusLoopHandle");
    }

    private static Config withTestPort(Config config) {
        Config baseConfig = config == null ? Config.createDefault() : config;
        Config.GatewayConfig gateway = baseConfig.gateway();
        if (gateway == null) {
            return baseConfig;
        }

        int port = availablePort();
        return baseConfig.withGateway(new Config.GatewayConfig(
            gateway.host(),
            port,
            gateway.auth(),
            gateway.rateLimit(),
            gateway.tls(),
            gateway.maxWebSocketConnections(),
            gateway.allowInsecureHttp(),
            gateway.trustProxy(),
            gateway.trustedHops()
        ));
    }

    private static int availablePort() {
        try (ServerSocket serverSocket = new ServerSocket(0)) {
            return serverSocket.getLocalPort();
        } catch (Exception e) {
            throw new RuntimeException("Unable to allocate a free TCP port for integration tests", e);
        }
    }

    private static final class CollectingWebSocketListener implements WebSocket.Listener {
        private final LinkedBlockingQueue<String> incoming;
        private final StringBuilder pending;

        private CollectingWebSocketListener(LinkedBlockingQueue<String> incoming) {
            this.incoming = incoming;
            this.pending = new StringBuilder();
        }

        @Override
        public CompletableFuture<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            pending.append(data);
            if (last) {
                incoming.offer(pending.toString());
                pending.setLength(0);
            }
            webSocket.request(1);
            return CompletableFuture.completedFuture(null);
        }
    }
}
