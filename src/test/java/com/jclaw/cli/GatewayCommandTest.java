package com.jclaw.cli;

import com.jclaw.agent.AgentLoop;
import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.channels.Channel;
import com.jclaw.channels.ChannelManager;
import com.jclaw.channels.TranscriberAwareChannel;
import com.jclaw.config.Config;
import com.jclaw.gateway.GatewayService;
import com.jclaw.heartbeat.HeartbeatService;
import com.jclaw.cron.CronService;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.state.StateManager;
import com.jclaw.voice.GroqTranscriber;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.when;

class GatewayCommandTest {

    @Test
    void shouldRecordLastChannelForNormalChannelsOnly() {
        assertFalse(GatewayCommand.shouldRecordLastChannel(null));
        assertFalse(GatewayCommand.shouldRecordLastChannel(" "));
        assertFalse(GatewayCommand.shouldRecordLastChannel("cli"));
        assertFalse(GatewayCommand.shouldRecordLastChannel("system"));
        assertFalse(GatewayCommand.shouldRecordLastChannel("subagent"));
        assertTrue(GatewayCommand.shouldRecordLastChannel("discord"));
        assertTrue(GatewayCommand.shouldRecordLastChannel("Slack"));
    }

    @Test
    void createGroqTranscriberReturnsNullWithoutGroqKey() {
        assertNull(GatewayCommand.createGroqTranscriber(null));

        Config withoutGroq = Config.createDefault().withProviders(
            new Config.ProvidersConfig(
                null,
                null,
                null,
                new Config.ProviderInfo("   ", null),
                null,
                null,
                null,
                null,
                null
            )
        );
        assertNull(GatewayCommand.createGroqTranscriber(withoutGroq));
    }

    @Test
    void createGroqTranscriberCreatesConfiguredTranscriber() {
        Config withGroq = Config.createDefault().withProviders(
            new Config.ProvidersConfig(
                null,
                null,
                null,
                new Config.ProviderInfo("api-key", "https://api.groq.local"),
                null,
                null,
                null,
                null,
                null
            )
        );

        GroqTranscriber transcriber = GatewayCommand.createGroqTranscriber(withGroq);

        assertNotNull(transcriber);
        assertTrue(transcriber.isAvailable());
    }

    @Test
    void createGatewayCronServiceCanBeCreated(@TempDir Path workspace) {
        Config config = Config.createDefault().withAgents(new Config.AgentsConfig(
            new Config.AgentDefaults(
                workspace.toString(),
                true,
                "anthropic",
                "claude-3-5-sonnet-20241022",
                8192,
                0.7,
                20
            )
        ));

        CronService cronService = GatewayCommand.createGatewayCronService(
            mock(AgentLoop.class),
            new MessageBus(),
            mock(StateManager.class),
            config
        );

        assertNotNull(cronService);
        assertFalse(cronService.isRunning());
    }

    @Test
    void attachVoiceTranscriberSkipsNullOrUnavailableTranscriber() {
        ChannelManager channels = new ChannelManager(Config.createDefault(), new MessageBus());
        channels.registerChannel("telegram", new RecordingTranscriberChannel("telegram"));
        channels.registerChannel("discord", new RecordingTranscriberChannel("discord"));
        channels.registerChannel("slack", new PlainRecordingChannel("slack"));

        GatewayCommand.attachVoiceTranscriber(channels, null);
        RecordingTranscriberChannel telegramBefore = (RecordingTranscriberChannel) channels.getChannel("telegram");
        assertNull(telegramBefore.transcriber);

        GroqTranscriber unavailable = mock(GroqTranscriber.class);
        when(unavailable.isAvailable()).thenReturn(false);
        GatewayCommand.attachVoiceTranscriber(channels, unavailable);
        assertNull(telegramBefore.transcriber);

        RecordingTranscriberChannel discord = (RecordingTranscriberChannel) channels.getChannel("discord");
        assertNull(discord.transcriber);
    }

    @Test
    void attachVoiceTranscriberAppliesToAwareChannelTargets() throws Exception {
        ChannelManager channels = new ChannelManager(Config.createDefault(), new MessageBus());
        RecordingTranscriberChannel telegram = new RecordingTranscriberChannel("telegram");
        RecordingTranscriberChannel discord = new RecordingTranscriberChannel("discord");
        RecordingTranscriberChannel slack = new RecordingTranscriberChannel("slack");
        channels.registerChannel("telegram", telegram);
        channels.registerChannel("discord", discord);
        channels.registerChannel("slack", slack);

        GroqTranscriber available = mock(GroqTranscriber.class);
        when(available.isAvailable()).thenReturn(true);

        GatewayCommand.attachVoiceTranscriber(channels, available);

        assertSame(available, telegram.transcriber);
        assertSame(available, discord.transcriber);
        assertSame(available, slack.transcriber);
    }

    @Test
    void shouldSkipInboundMessagesWithInvalidRoutingData() throws Exception {
        AgentLoop agent = mock(AgentLoop.class);
        MessageBus bus = new MessageBus(10);
        StateManager state = mock(StateManager.class);
        GatewayService gateway = mock(GatewayService.class);

        AtomicBoolean running = new AtomicBoolean(true);
        Object inboundLoop = invokeStartInboundLoop(
            agent,
            bus,
            state,
            running,
            ExecutionContext.none(),
            gateway
        );
        bus.publishInbound(new InboundMessage(null, "u", "c", "hello", null, null, null));
        bus.publishInbound(new InboundMessage("discord", "u", null, "hello", null, null, null));
        bus.publishInbound(new InboundMessage("discord", "u", "c", "  ", null, null, null));

        verify(agent, never()).processDirect(anyString(), anyString(), any());
        verifyNoInteractions(state);
        assertNull(waitForOutbound(bus, 400));
        awaitLoopAndClear(inboundLoop, running);
    }

    @Test
    void startInboundLoopPublishesResponseForValidMessage() throws Exception {
        AgentLoop agent = mock(AgentLoop.class);
        when(
            agent.processDirect(anyString(), anyString(), any(ExecutionContext.class))
        ).thenReturn("agent response");

        MessageBus bus = new MessageBus(10);
        StateManager state = mock(StateManager.class);
        AtomicBoolean running = new AtomicBoolean(true);
        GatewayService gateway = mock(GatewayService.class);

        Object inboundLoop = invokeStartInboundLoop(
            agent,
            bus,
            state,
            running,
            ExecutionContext.none(),
            gateway
        );

        InboundMessage inbound = new InboundMessage("discord", "user-1", "chat-1", "ping", null, null, null);
        assertTrue(bus.publishInbound(inbound));

        OutboundMessage outbound = waitForOutbound(bus, 2_000);
        assertNotNull(outbound);
        assertEquals("discord", outbound.channel());
        assertEquals("chat-1", outbound.chatId());
        assertEquals("agent response", outbound.content());

        verify(state).setLastChannel("discord");
        verify(state).setLastChatID("chat-1");
        awaitLoopAndClear(inboundLoop, running);
    }

    @Test
    void startInboundLoopBuildsSessionFromChannelAndChatWhenSessionMissing() throws Exception {
        AgentLoop agent = mock(AgentLoop.class);
        when(
            agent.processDirect(eq("ping"), eq("discord:chat-1"), any(ExecutionContext.class))
        ).thenReturn("reply");

        MessageBus bus = new MessageBus(10);
        StateManager state = mock(StateManager.class);
        AtomicBoolean running = new AtomicBoolean(true);
        GatewayService gateway = mock(GatewayService.class);

        Object inboundLoop = invokeStartInboundLoop(
            agent,
            bus,
            state,
            running,
            ExecutionContext.none(),
            gateway
        );

        InboundMessage inbound = new InboundMessage("discord", "user-1", "chat-1", "ping", null, null, null);
        assertTrue(bus.publishInbound(inbound));

        OutboundMessage outbound = waitForOutbound(bus, 2_000);
        assertNotNull(outbound);
        assertEquals("reply", outbound.content());

        verify(agent, timeout(2_000))
            .processDirect(eq("ping"), eq("discord:chat-1"), any(ExecutionContext.class));
        awaitLoopAndClear(inboundLoop, running);
    }

    @Test
    void startInboundLoopPublishesErrorResponseWhenAgentThrows() throws Exception {
        AgentLoop agent = mock(AgentLoop.class);
        when(
            agent.processDirect(anyString(), anyString(), any(ExecutionContext.class))
        ).thenThrow(new IllegalStateException("agent unavailable"));

        MessageBus bus = new MessageBus(10);
        StateManager state = mock(StateManager.class);
        AtomicBoolean running = new AtomicBoolean(true);
        GatewayService gateway = mock(GatewayService.class);

        Object inboundLoop = invokeStartInboundLoop(
            agent,
            bus,
            state,
            running,
            ExecutionContext.none(),
            gateway
        );

        assertTrue(bus.publishInbound(new InboundMessage("discord", "user-1", "chat-1", "ping", null, null, null)));

        OutboundMessage outbound = waitForOutbound(bus, 1_000);
        assertNotNull(outbound);
        assertEquals("Error: agent unavailable", outbound.content());
        verify(gateway, never()).sendToSession(anyString(), anyString());

        awaitLoopAndClear(inboundLoop, running);
    }

    @Test
    void startInboundLoopSkipsSystemMessages() throws Exception {
        AgentLoop agent = mock(AgentLoop.class);
        when(agent.processDirect(anyString(), anyString(), any(ExecutionContext.class))).thenReturn("agent response");
        MessageBus bus = new MessageBus(10);
        StateManager state = mock(StateManager.class);
        AtomicBoolean running = new AtomicBoolean(true);
        GatewayService gateway = mock(GatewayService.class);

        Object inboundLoop = invokeStartInboundLoop(
            agent,
            bus,
            state,
            running,
            ExecutionContext.none(),
            gateway
        );

        assertTrue(bus.publishInbound(new InboundMessage("system", "user-1", "chat-1", "ping", null, null, null)));
        verifyNoInteractions(state);
        assertNull(waitForOutbound(bus, 500));
        awaitLoopAndClear(inboundLoop, running);
        verify(agent, never()).processDirect(anyString(), anyString(), any(ExecutionContext.class));
    }

    @Test
    void startInboundLoopDropsOutboundForNonWebsocketWhenOutboundQueueIsFull() throws Exception {
        AgentLoop agent = mock(AgentLoop.class);
        when(agent.processDirect(anyString(), anyString(), any(ExecutionContext.class))).thenReturn("reply");
        MessageBus bus = new MessageBus(1);
        StateManager state = mock(StateManager.class);
        AtomicBoolean running = new AtomicBoolean(true);
        GatewayService gateway = mock(GatewayService.class);

        assertTrue(bus.publishOutbound(new OutboundMessage("other", "c", "seed", null)));

        Object inboundLoop = invokeStartInboundLoop(
            agent,
            bus,
            state,
            running,
            ExecutionContext.none(),
            gateway
        );

        assertTrue(bus.publishInbound(new InboundMessage("discord", "user-1", "chat-1", "ping", null, null, null)));

        awaitDroppedOutboundCount(bus, 1, 1_000);

        verify(gateway, never()).sendToSession(anyString(), anyString());

        awaitLoopAndClear(inboundLoop, running);
    }

    @Test
    void startInboundLoopSendsBusyNoticeForWebsocketWhenOutboundQueueFull() throws Exception {
        AgentLoop agent = mock(AgentLoop.class);
        when(agent.processDirect(anyString(), anyString(), any(ExecutionContext.class))).thenReturn("reply");
        MessageBus bus = new MessageBus(1);
        StateManager state = mock(StateManager.class);
        AtomicBoolean running = new AtomicBoolean(true);
        GatewayService gateway = mock(GatewayService.class);

        // Fill outbound queue so publishOutboundOrThrow always throws MessagePublishException in inbound loop.
        assertTrue(bus.publishOutbound(new OutboundMessage("other", "c", "seed", null)));

        Object inboundLoop = invokeStartInboundLoop(
            agent,
            bus,
            state,
            running,
            ExecutionContext.none(),
            gateway
        );

        assertTrue(bus.publishInbound(new InboundMessage("websocket", "user-1", "chat-1", "ping", null, null, null)));

        verify(gateway, timeout(2_000).times(1))
            .sendToSession("chat-1", "JClaw is currently busy. Please retry your message.");

        awaitLoopAndClear(inboundLoop, running);
    }

    @Test
    void startOutboundLoopRoutesWebsocketMessagesToGateway() throws Exception {
        GatewayService gateway = mock(GatewayService.class);
        ChannelManager channels = mock(ChannelManager.class);
        MessageBus bus = new MessageBus(10);
        AtomicBoolean running = new AtomicBoolean(true);

        Object outboundLoop = invokeStartOutboundLoop(gateway, channels, bus, running);
        assertTrue(bus.publishOutbound(new OutboundMessage("websocket", "socket-chat", "hello", null)));

        verify(gateway, timeout(2_000).times(1))
            .sendToSession("socket-chat", "hello");

        awaitLoopAndClear(outboundLoop, running);
        verify(channels, never()).dispatchOutboundOrThrow(any(OutboundMessage.class));
    }

    @Test
    void startOutboundLoopSkipsCliAndHttpChannels() throws Exception {
        GatewayService gateway = mock(GatewayService.class);
        ChannelManager channels = mock(ChannelManager.class);
        MessageBus bus = new MessageBus(10);
        AtomicBoolean running = new AtomicBoolean(true);

        Object outboundLoop = invokeStartOutboundLoop(gateway, channels, bus, running);
        assertTrue(bus.publishOutbound(new OutboundMessage("cli", "chat", "hello", null)));
        assertTrue(bus.publishOutbound(new OutboundMessage("http", "chat", "status", null)));

        verify(gateway, never()).sendToSession(anyString(), anyString());
        assertEquals(0, drainOutboundMessages(bus, 3_000));
        verify(channels, never()).dispatchOutboundOrThrow(any(OutboundMessage.class));
        awaitLoopAndClear(outboundLoop, running);
    }

    @Test
    void startOutboundLoopContinuesAfterDispatchError() throws Exception {
        GatewayService gateway = mock(GatewayService.class);
        ChannelManager channels = mock(ChannelManager.class);
        AtomicInteger dispatchCount = new AtomicInteger();
        when(channels.dispatchOutboundOrThrow(any(OutboundMessage.class))).thenAnswer(invocation -> {
            if (dispatchCount.getAndIncrement() == 0) {
                throw new IllegalStateException("boom");
            }
            return true;
        });
        MessageBus bus = new MessageBus(10);
        AtomicBoolean running = new AtomicBoolean(true);

        Object outboundLoop = invokeStartOutboundLoop(gateway, channels, bus, running);

        assertTrue(bus.publishOutbound(new OutboundMessage("discord", "chat-1", "first", null)));
        assertTrue(bus.publishOutbound(new OutboundMessage("discord", "chat-2", "second", null)));

        verify(channels, timeout(3_000).atLeast(2)).dispatchOutboundOrThrow(any(OutboundMessage.class));
        awaitLoopAndClear(outboundLoop, running);
    }

    @Test
    void awaitLoopTerminationReturnsImmediatelyForNullLoop() throws Exception {
        invokeAwaitLoopTermination(null, "null");
    }

    @Test
    void awaitLoopTerminationReturnsWhenInterruptedByCaller() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        Object loopHandle = createLoopHandle(null, latch);

        Thread.currentThread().interrupt();
        invokeAwaitLoopTermination(loopHandle, "test");
        assertTrue(Thread.currentThread().isInterrupted());
        Thread.interrupted();
    }

    @Test
    void awaitLoopTerminationTimesOutWhenLoopDoesNotStop() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        Object loopHandle = createLoopHandle(null, latch);

        long started = System.nanoTime();
        invokeAwaitLoopTermination(loopHandle, "stuck");
        assertEquals(1, latch.getCount());
        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
        assertTrue(elapsed.toMillis() >= 1_800);
        assertTrue(elapsed.toMillis() < 3_500);
    }

    @Test
    void createGatewayHeartbeatServicePublishesResultWhenAgentRespondsNonSilent(@TempDir Path workspace) throws Exception {
        Config base = Config.createDefault();
        Config config = base.withAgents(new Config.AgentsConfig(
            new Config.AgentDefaults(
                workspace.toString(),
                true,
                "anthropic",
                "claude-3-5-sonnet-20241022",
                8192,
                0.7,
                20
            )
        ));
        Files.writeString(workspace.resolve("HEARTBEAT.md"), "Check tasks");

        MessageBus bus = new MessageBus(10);
        AgentLoop agent = mock(AgentLoop.class);
        when(agent.processHeartbeat(
            anyString(),
            anyString(),
            anyString(),
            any(ExecutionContext.class)
        )).thenReturn("check queue");
        StateManager state = mock(StateManager.class);
        when(state.getLastChannel()).thenReturn("cli");
        when(state.getLastChatID()).thenReturn("cli-chat");

        HeartbeatService service = GatewayCommand.createGatewayHeartbeatService(
            agent,
            bus,
            state,
            config,
            ExecutionContext.none()
        );

        service.executeHeartbeat();

        OutboundMessage outbound = waitForOutbound(bus, 1_000);
        assertNotNull(outbound);
        assertEquals("cli", outbound.channel());
        assertEquals("cli-chat", outbound.chatId());
        assertEquals("Heartbeat Alert: check queue", outbound.content());
        verify(state).getLastChannel();
        verify(state).getLastChatID();
    }

    @Test
    void createGatewayHeartbeatServiceSkipsOutboundWhenHeartbeatResponseIsSilent(@TempDir Path workspace) throws Exception {
        Config config = Config.createDefault().withAgents(new Config.AgentsConfig(
            new Config.AgentDefaults(
                workspace.toString(),
                true,
                "anthropic",
                "claude-3-5-sonnet-20241022",
                8192,
                0.7,
                20
            )
        ));
        Files.writeString(workspace.resolve("HEARTBEAT.md"), "Check tasks");

        MessageBus bus = new MessageBus(10);
        AgentLoop agent = mock(AgentLoop.class);
        when(agent.processHeartbeat(
            anyString(),
            anyString(),
            anyString(),
            any(ExecutionContext.class)
        )).thenReturn("HEARTBEAT_OK");
        StateManager state = mock(StateManager.class);
        when(state.getLastChannel()).thenReturn("cli");
        when(state.getLastChatID()).thenReturn("cli-chat");

        HeartbeatService service = GatewayCommand.createGatewayHeartbeatService(
            agent,
            bus,
            state,
            config,
            ExecutionContext.none()
        );

        service.executeHeartbeat();

        assertNull(waitForOutbound(bus, 700));
        verify(state).getLastChannel();
        verify(state).getLastChatID();
    }

    @Test
    void createGatewayHeartbeatServicePublishesErrorResultWhenAgentThrows(@TempDir Path workspace) throws Exception {
        Config config = Config.createDefault().withAgents(new Config.AgentsConfig(
            new Config.AgentDefaults(
                workspace.toString(),
                true,
                "anthropic",
                "claude-3-5-sonnet-20241022",
                8192,
                0.7,
                20
            )
        ));
        Files.writeString(workspace.resolve("HEARTBEAT.md"), "Check tasks");

        MessageBus bus = new MessageBus(10);
        AgentLoop agent = mock(AgentLoop.class);
        when(agent.processHeartbeat(
            anyString(),
            anyString(),
            anyString(),
            any(ExecutionContext.class)
        )).thenThrow(new IllegalStateException("boom"));
        StateManager state = mock(StateManager.class);
        when(state.getLastChannel()).thenReturn("cli");
        when(state.getLastChatID()).thenReturn("cli-chat");

        HeartbeatService service = GatewayCommand.createGatewayHeartbeatService(
            agent,
            bus,
            state,
            config,
            ExecutionContext.none()
        );

        service.executeHeartbeat();

        assertNull(waitForOutbound(bus, 700));
    }

    @Test
    void createGatewayHeartbeatServiceDoesNothingWhenDisabled(@TempDir Path workspace) throws InterruptedException {
        Config config = Config.createDefault()
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    workspace.toString(),
                    true,
                    "anthropic",
                    "claude-3-5-sonnet-20241022",
                    8192,
                    0.7,
                    20
                )
            ))
            .withHeartbeat(new Config.HeartbeatConfig(false, 30));

        MessageBus bus = new MessageBus(10);
        AgentLoop agent = mock(AgentLoop.class);
        StateManager state = mock(StateManager.class);

        HeartbeatService service = GatewayCommand.createGatewayHeartbeatService(
            agent,
            bus,
            state,
            config,
            ExecutionContext.none()
        );

        service.executeHeartbeat();

        assertNull(waitForOutbound(bus, 200));
        verifyNoInteractions(agent);
        verifyNoInteractions(state);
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

    private static void awaitLoopAndClear(Object loopHandle, AtomicBoolean running) throws Exception {
        running.set(false);
        invokeAwaitLoopTermination(loopHandle, "test");
    }

    private static OutboundMessage waitForOutbound(MessageBus bus, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            OutboundMessage outbound = bus.subscribeOutbound(100, TimeUnit.MILLISECONDS);
            if (outbound != null) {
                return outbound;
            }
        }
        return null;
    }

    private static int drainOutboundMessages(MessageBus bus, long timeoutMs) throws InterruptedException {
        int drained = 0;
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            OutboundMessage outbound = bus.subscribeOutbound(25, TimeUnit.MILLISECONDS);
            if (outbound != null) {
                drained++;
            }
        }
        return drained;
    }

    private static void awaitDroppedOutboundCount(MessageBus bus, long expectedCount, long timeoutMs)
        throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (bus.droppedOutboundCount() < expectedCount && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
        }
    }

    private static Class<?> loopHandleClass() throws ClassNotFoundException {
        return Class.forName("com.jclaw.cli.GatewayCommand$BusLoopHandle");
    }

    private static Object createLoopHandle(Thread thread, CountDownLatch latch) throws Exception {
        Constructor<?> ctor = loopHandleClass().getDeclaredConstructor(Thread.class, CountDownLatch.class);
        ctor.setAccessible(true);
        return ctor.newInstance(thread, latch);
    }

    private static final class RecordingTranscriberChannel implements Channel, TranscriberAwareChannel {
        private final String name;
        private GroqTranscriber transcriber;

        private RecordingTranscriberChannel(String name) {
            this.name = name;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }

        @Override
        public void send(OutboundMessage message) {
        }

        @Override
        public boolean isRunning() {
            return false;
        }

        @Override
        public void setTranscriber(GroqTranscriber transcriber) {
            this.transcriber = transcriber;
        }
    }

    private static final class PlainRecordingChannel implements Channel {
        private final String name;

        private PlainRecordingChannel(String name) {
            this.name = name;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public void start() {
        }

        @Override
        public void stop() {
        }

        @Override
        public void send(OutboundMessage message) {
        }

        @Override
        public boolean isRunning() {
            return false;
        }
    }
}
