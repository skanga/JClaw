package com.jclaw.cli;

import com.jclaw.agent.AgentLoop;
import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessagePublishException;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.channels.Channel;
import com.jclaw.channels.ChannelManager;
import com.jclaw.channels.TranscriberAwareChannel;
import com.jclaw.channels.InboundQueuePolicy;
import com.jclaw.config.Config;
import com.jclaw.cron.CronJob;
import com.jclaw.cron.CronService;
import com.jclaw.gateway.GatewayService;
import com.jclaw.heartbeat.HeartbeatService;
import com.jclaw.providers.LLMProvider;
import com.jclaw.providers.ProviderFactory;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.state.StateManager;
import com.jclaw.tools.ExecTool;
import com.jclaw.tools.ToolResult;
import com.jclaw.util.JsonMappers;
import com.jclaw.util.TextUtils;
import com.jclaw.voice.GroqTranscriber;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class GatewayCommand {
    private static final Logger log = LoggerFactory.getLogger(GatewayCommand.class);

    private GatewayCommand() {}

    public static void run(String[] args) throws Exception {
        CliUtils.GatewayCommandOptions options = CliUtils.parseGatewayCommandOptions(args);
        if (options.debug()) {
            CliUtils.enableDebugMode();
        }

        StartupShutdownCoordinator lifecycleCoordinator = new StartupShutdownCoordinator("gateway");
        AtomicBoolean running = new AtomicBoolean(true);
        boolean startupComplete = false;

        Runtime.getRuntime().addShutdownHook(new Thread(
            lifecycleCoordinator::shutdown,
            "jclaw-gateway-shutdown"
        ));

        try {
            Config config = CliUtils.loadConfigOrThrow();
            if (options.allowInsecureHttp()) {
                Config.GatewayConfig gw = config.gateway();
                gw = new Config.GatewayConfig(
                    gw.host(),
                    gw.port(),
                    gw.auth(),
                    gw.rateLimit(),
                    gw.tls(),
                    gw.maxWebSocketConnections(),
                    true,
                    gw.trustProxy(),
                    gw.trustedHops(),
                    gw.bus()
                );
                config = config.withGateway(gw);
            }
            LLMProvider provider = ProviderFactory.create(config);
            lifecycleCoordinator.register(ProviderFactory::shutdownExecutors);

            ExecutionContext lifecycleContext = ExecutionContext.cancellable();
            MessageBus bus = createMessageBus(config);
            AgentLoop agent = new AgentLoop(config.workspacePath(), config, provider);
            lifecycleCoordinator.register(agent::shutdown);
            // Push agent responses from tools and async callbacks back through one outbound channel.
            agent.setMessageSendCallback((channel, chatId, content) ->
                bus.publishOutboundOrThrow(new OutboundMessage(channel, chatId, content, null, null))
            );

            StateManager state = new StateManager(config.workspacePath());
            lifecycleCoordinator.register(() -> {
                try {
                    state.flush();
                } catch (Exception e) {
                    log.warn("Failed to flush state", e);
                }
            });

            GatewayService gateway = new GatewayService(config, bus);
            lifecycleCoordinator.register(gateway::stop);

            ChannelManager channels = new ChannelManager(config, bus);
            lifecycleCoordinator.register(() -> channels.stopAll(lifecycleContext));
            channels.initializeChannels();
            attachVoiceTranscriber(channels, createGroqTranscriber(config));

            CronService cronService = createGatewayCronService(agent, bus, state, config);
            lifecycleCoordinator.register(cronService::shutdown);
            agent.registerCronTool(cronService);

            HeartbeatService heartbeat = createGatewayHeartbeatService(agent, bus, state, config, lifecycleContext);
            lifecycleCoordinator.register(heartbeat::stop);

            BusLoopHandle inboundLoop = startInboundLoop(agent, bus, state, running, lifecycleContext, gateway);
            BusLoopHandle outboundLoop = startOutboundLoop(
                gateway,
                channels,
                bus,
                running,
                Path.of(config.workspacePath(), ".jclaw", "dead-letter-outbound.jsonl")
            );
            lifecycleCoordinator.register(() -> awaitLoopTermination(inboundLoop, outboundLoop));
            lifecycleCoordinator.register(bus::close);
            lifecycleCoordinator.register(() -> {
                lifecycleContext.cancel("gateway shutdown");
                if (inboundLoop.thread() != null) {
                    inboundLoop.thread().interrupt();
                }
                if (outboundLoop.thread() != null) {
                    outboundLoop.thread().interrupt();
                }
            });
            lifecycleCoordinator.register(() -> running.set(false));

            // Start services with explicit feedback
            gateway.start();
            System.out.println("[ok] Gateway started on " + config.gateway().host() + ":" + config.gateway().port());

            channels.startAll(lifecycleContext);
            // Preserve startup order: gateway first then channels to ensure message sink is ready before ingress handlers appear.
            int runningChannels = channels.getRunningCount();
            if (runningChannels > 0) {
                System.out.println("[ok] Channels started (" + runningChannels + " running)");
            } else {
                System.out.println("- No channels enabled");
            }

            cronService.start();
            int cronJobs = cronService.listJobs().size();
            long enabledJobs = cronService.listJobs().stream().filter(CronJob::enabled).count();
            System.out.println("[ok] Cron service started (" + cronJobs + " jobs, " + enabledJobs + " enabled)");

            heartbeat.start();
            System.out.println("[ok] Heartbeat service started");

            startupComplete = true;

            System.out.println("\nAll services running. Press Ctrl+C to stop.");

            try {
                while (running.get()) {
                    Thread.sleep(1000);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                running.set(false);
            }
        } catch (Exception e) {
            if (!startupComplete) {
                throw new StartupFailureException("gateway", "initialization", e);
            }
            throw e;
        } finally {
            try {
                System.out.println("\nShutting down...");
                lifecycleCoordinator.shutdown();
                System.out.println("[ok] All services stopped");
            } catch (Exception shutdownFailure) {
                log.error("Gateway shutdown failed", shutdownFailure);
            }
        }
    }

    private static record BusLoopHandle(Thread thread, CountDownLatch stopped) {
    }

    private static void awaitLoopTermination(BusLoopHandle inboundLoop, BusLoopHandle outboundLoop) {
        awaitLoopTermination(inboundLoop, "inbound");
        awaitLoopTermination(outboundLoop, "outbound");
    }

    private static void awaitLoopTermination(BusLoopHandle loop, String label) {
        if (loop == null) {
            return;
        }
        try {
            if (!loop.stopped().await(2, TimeUnit.SECONDS)) {
                log.warn("[gateway] timed out waiting for {} loop shutdown", label);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[gateway] interrupted while waiting for {} loop shutdown", label);
        }
    }

    private static BusLoopHandle startInboundLoop(
        AgentLoop agent,
        MessageBus bus,
        StateManager state,
        AtomicBoolean running,
        ExecutionContext lifecycleContext,
        GatewayService gateway
    ) {
        CountDownLatch stopped = new CountDownLatch(1);
        Thread loop = new Thread(() -> {
            try {
                while (running.get() && !bus.isClosed()) {
                try {
                    InboundMessage in = bus.consumeInbound(1, TimeUnit.SECONDS);
                    if (in == null || in.channel() == null || in.chatId() == null) {
                        continue;
                    }
                    if (in.requestId() != null) {
                        MDC.put("requestId", in.requestId());
                    }
                    if (in.content() == null || in.content().isBlank()) {
                        continue;
                    }

                    if ("system".equals(in.channel())) {
                        log.debug("[agent] System message from {} (len={}) - acknowledged", in.chatId(), in.content().length());
                        continue;
                    }

                    String session = in.sessionKey();
                    if (session == null || session.isBlank()) {
                        session = in.channel() + ":" + in.chatId();
                    }

                    if (shouldRecordLastChannel(in.channel())) {
                        try {
                            // Track last active channel/chat for heartbeat and contextual follow-up continuity.
                            state.setLastChannel(in.channel());
                            state.setLastChatID(in.chatId());
                        } catch (Exception e) {
                            log.warn("Failed to save state", e);
                        }
                    }

                    String response;
                    try {
                        ExecutionContext requestContext = lifecycleContext.childWithTimeout(Duration.ofMinutes(5));
                        response = agent.processDirect(in.content(), session, requestContext);
                    } catch (Exception e) {
                        response = "Error: " + e.getMessage();
                    }

                    if (response != null && !response.isBlank()) {
                        try {
                            bus.publishOutboundOrThrow(new OutboundMessage(in.channel(), in.chatId(), response, null, in.requestId()));
                        } catch (MessagePublishException e) {
                            if (gateway != null && "websocket".equals(in.channel())) {
                                gateway.sendToSession(in.chatId(), InboundQueuePolicy.BUSY_MESSAGE);
                            } else {
                                log.warn("Outbound queue full for response to {}/{}", in.channel(), in.chatId());
                            }
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    log.error("Gateway message loop error", e);
                } finally {
                    MDC.remove("requestId");
                }
            }
            } finally {
                stopped.countDown();
            }
        }, "jclaw-gateway-inbound");
        loop.setDaemon(true);
        loop.start();
        return new BusLoopHandle(loop, stopped);
    }

    private static BusLoopHandle startOutboundLoop(
        GatewayService gateway,
        ChannelManager channels,
        MessageBus bus,
        AtomicBoolean running,
        Path deadLetterPath
    ) {
        CountDownLatch stopped = new CountDownLatch(1);
        Thread loop = new Thread(() -> {
            try {
                while (running.get() && !bus.isClosed()) {
                    try {
                        OutboundMessage out = bus.subscribeOutbound(5, TimeUnit.MILLISECONDS);
                        if (out == null) {
                            continue;
                        }
                        if (out.requestId() != null) {
                            MDC.put("requestId", out.requestId());
                        }

                        String channel = out.channel() == null ? "" : out.channel().trim().toLowerCase(Locale.ROOT);
                        if (channel.isBlank()) {
                            continue;
                        }
                        // Route websocket/http/cli specially to avoid channel dispatch recursion.
                        if ("websocket".equals(channel)) {
                            gateway.sendToSession(out.chatId(), out.content());
                            continue;
                        }
                        if ("http".equals(channel)) {
                            continue;
                        }
                        if ("cli".equals(channel)) {
                            continue;
                        }
                        dispatchOutboundWithRetry(out, channels, deadLetterPath);

                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    } catch (Exception e) {
                        log.error("Gateway outbound loop error", e);
                    } finally {
                        MDC.remove("requestId");
                    }
                }
            } finally {
                stopped.countDown();
            }
        }, "jclaw-gateway-outbound");
        loop.setPriority(Thread.MAX_PRIORITY);
        loop.setDaemon(true);
        loop.start();
        return new BusLoopHandle(loop, stopped);
    }

    // Backward-compatible wrapper used in tests
    private static BusLoopHandle startOutboundLoop(
        GatewayService gateway,
        ChannelManager channels,
        MessageBus bus,
        AtomicBoolean running
    ) {
        Path deadLetterPath = Path.of(
            Config.createDefault().workspacePath(),
            ".jclaw",
            "dead-letter-outbound.jsonl"
        );
        return startOutboundLoop(gateway, channels, bus, running, deadLetterPath);
    }

    private static void dispatchOutboundWithRetry(OutboundMessage out, ChannelManager channels, Path deadLetterPath) {
        IllegalStateException lastFailure = null;
        int attempts = 0;
        for (; attempts < 3; attempts++) {
            try {
                channels.dispatchOutboundOrThrow(out);
                return;
            } catch (IllegalStateException e) {
                lastFailure = e;
                if (attempts >= 2 || Thread.currentThread().isInterrupted()) {
                    break;
                }
                long backoffMs = 50L * (1L << attempts);
                log.warn(
                    "Failed to dispatch outbound message to {}/{} (attempt {}/3): {}",
                    out.channel(),
                    out.chatId(),
                    attempts + 1,
                    e.getMessage()
                );
                try {
                    Thread.sleep(backoffMs);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        log.warn(
            "Giving up dispatch for {}/{} after {} attempts; persisting to dead-letter",
            out.channel(),
            out.chatId(),
            attempts + 1
        );
        persistOutboundDeadLetter(out, deadLetterPath, attempts + 1, lastFailure);
    }

    private static void persistOutboundDeadLetter(
        OutboundMessage out,
        Path deadLetterPath,
        int attempts,
        Throwable failure
    ) {
        if (deadLetterPath == null) {
            return;
        }
        try {
            if (deadLetterPath.getParent() != null) {
                Files.createDirectories(deadLetterPath.getParent());
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("failedAt", Instant.now().toString());
            payload.put("attempts", attempts);
        payload.put("channel", out.channel());
        payload.put("chatId", out.chatId());
        payload.put("content", out.content());
        payload.put("metadata", out.metadata());
        payload.put("requestId", out.requestId());
        if (failure != null) {
            payload.put("errorType", failure.getClass().getName());
            payload.put("errorMessage", String.valueOf(failure.getMessage()));
        }
            String line = OUTBOUND_DEAD_LETTER_MAPPER.writeValueAsString(payload);
            Files.writeString(
                deadLetterPath,
                line + System.lineSeparator(),
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND
            );
        } catch (IOException e) {
            log.warn("Failed to persist outbound dead-letter for {}/{}", out.channel(), out.chatId(), e);
        }
    }

    private static final ObjectMapper OUTBOUND_DEAD_LETTER_MAPPER = JsonMappers.json();

    public static CronService createGatewayCronService(
            AgentLoop agent,
            MessageBus bus,
            StateManager state,
            Config config
    ) {
        Path storePath = Path.of(config.workspacePath(), "cron", "jobs.json");
        ExecTool execTool = new ExecTool(config.workspacePath(), true);
        return new CronService(storePath.toString(), job ->
            CronCommand.executeCronJob(agent, bus, state, execTool, job)
        );
    }

    public static HeartbeatService createGatewayHeartbeatService(
        AgentLoop agent,
        MessageBus bus,
        StateManager state,
        Config config,
        ExecutionContext lifecycleContext
    ) {
        int interval = config.heartbeat() != null ? config.heartbeat().interval() : 30;
        boolean enabled = config.heartbeat() != null && config.heartbeat().enabled();
        HeartbeatService service = new HeartbeatService(
            config.workspacePath(),
            interval,
            enabled,
            (prompt, channel, chatId) -> {
                try {
                    ExecutionContext heartbeatContext = lifecycleContext.childWithTimeout(Duration.ofMinutes(5));
                    String response = agent.processHeartbeat(prompt, channel, chatId, heartbeatContext);
                    if (response == null || response.isBlank()) {
                        return ToolResult.silent("Heartbeat OK");
                    }
                    if ("HEARTBEAT_OK".equals(response)) {
                        return ToolResult.silent(response);
                    }
                    return ToolResult.success(response);
                } catch (Exception e) {
                    return ToolResult.error("Heartbeat error: " + e.getMessage(), e);
                }
            }
        );
        service.setMessageBus(bus);
        service.setStateManager(state);
        return service;
    }

    public static boolean shouldRecordLastChannel(String channel) {
        if (!TextUtils.hasText(channel)) {
            return false;
        }
        String normalized = channel.toLowerCase(Locale.ROOT);
        return !normalized.equals("cli")
            && !normalized.equals("system")
            && !normalized.equals("subagent");
    }

    public static GroqTranscriber createGroqTranscriber(Config config) {
        if (config == null || config.providers() == null || config.providers().groq() == null) {
            return null;
        }
        String apiKey = config.providers().groq().apiKey();
        if (!TextUtils.hasText(apiKey)) {
            return null;
        }
        return new GroqTranscriber(apiKey);
    }

    public static void attachVoiceTranscriber(ChannelManager channels, GroqTranscriber transcriber) {
        if (channels == null || transcriber == null || !transcriber.isAvailable()) {
            return;
        }
        attachVoiceTranscriber(channels.getChannel("telegram"), transcriber, "Telegram");
        attachVoiceTranscriber(channels.getChannel("discord"), transcriber, "Discord");
        attachVoiceTranscriber(channels.getChannel("slack"), transcriber, "Slack");
    }

    private static void attachVoiceTranscriber(Channel channel, GroqTranscriber transcriber, String name) {
        if (channel instanceof TranscriberAwareChannel transcriberAwareChannel) {
            transcriberAwareChannel.setTranscriber(transcriber);
            System.out.println("Groq transcription attached to " + name + " channel");
        }
    }

    static MessageBus createMessageBus(Config config) {
        Config.GatewayBus busConfig = config.gateway() == null ? null : config.gateway().bus();
        Integer inbound = busConfig == null ? null : busConfig.inboundCapacity();
        Integer outbound = busConfig == null ? null : busConfig.outboundCapacity();
        if (inbound != null && outbound != null) {
            return new MessageBus(inbound, outbound);
        }
        if (inbound != null) {
            return new MessageBus(inbound, MessageBus.DEFAULT_QUEUE_CAPACITY);
        }
        if (outbound != null) {
            return new MessageBus(MessageBus.DEFAULT_QUEUE_CAPACITY, outbound);
        }
        return new MessageBus();
    }

}
