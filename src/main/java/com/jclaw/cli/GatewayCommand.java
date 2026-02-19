package com.jclaw.cli;

import com.jclaw.agent.AgentLoop;
import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessagePublishException;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.channels.Channel;
import com.jclaw.channels.ChannelManager;
import com.jclaw.channels.TranscriberAwareChannel;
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
import com.jclaw.util.TextUtils;
import com.jclaw.voice.GroqTranscriber;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class GatewayCommand {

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
            LLMProvider provider = ProviderFactory.create(config);
            lifecycleCoordinator.register(ProviderFactory::shutdownExecutors);

            ExecutionContext lifecycleContext = ExecutionContext.cancellable();
            MessageBus bus = new MessageBus();
            AgentLoop agent = new AgentLoop(config.workspacePath(), config, provider);
            lifecycleCoordinator.register(agent::shutdown);
            agent.setMessageSendCallback((channel, chatId, content) ->
                bus.publishOutboundOrThrow(new OutboundMessage(channel, chatId, content, null))
            );

            StateManager state = new StateManager(config.workspacePath());
            lifecycleCoordinator.register(() -> {
                try {
                    state.flush();
                } catch (Exception ignored) {
                    System.err.println("Failed to flush state");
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
            BusLoopHandle outboundLoop = startOutboundLoop(gateway, channels, bus, running);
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
                System.err.println("Shutdown failed: " + shutdownFailure.getMessage());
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
                System.err.println("[gateway] timed out waiting for " + label + " loop shutdown");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("[gateway] interrupted while waiting for " + label + " loop shutdown");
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
                    if (in.content() == null || in.content().isBlank()) {
                        continue;
                    }

                    if ("system".equals(in.channel())) {
                        System.err.println("[agent] System message from " + in.chatId() + " (len=" + in.content().length() + ") - acknowledged");
                        continue;
                    }

                    String session = in.sessionKey();
                    if (session == null || session.isBlank()) {
                        session = in.channel() + ":" + in.chatId();
                    }

                    if (shouldRecordLastChannel(in.channel())) {
                        try {
                            state.setLastChannel(in.channel());
                            state.setLastChatID(in.chatId());
                        } catch (Exception e) {
                            System.err.println("Failed to save state: " + e.getMessage());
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
                            bus.publishOutboundOrThrow(new OutboundMessage(in.channel(), in.chatId(), response, null));
                        } catch (MessagePublishException e) {
                            if (gateway != null && "websocket".equals(in.channel())) {
                                gateway.sendToSession(in.chatId(), "JClaw is currently busy. Please retry your message.");
                            } else {
                                System.err.println(
                                    "Outbound queue full for response to "
                                        + in.channel() + "/" + in.chatId()
                                );
                            }
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    System.err.println("Gateway message loop error: " + e.getMessage());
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
        AtomicBoolean running
    ) {
        CountDownLatch stopped = new CountDownLatch(1);
        Thread loop = new Thread(() -> {
            try {
            while (running.get() && !bus.isClosed()) {
                try {
                    OutboundMessage out = bus.subscribeOutbound(1, TimeUnit.SECONDS);
                    if (out == null) {
                        continue;
                    }

                    if ("websocket".equals(out.channel())) {
                        gateway.sendToSession(out.chatId(), out.content());
                        continue;
                    }
                    if ("http".equals(out.channel())) {
                        continue;
                    }
                    if ("cli".equals(out.channel())) {
                        continue;
                    }

                    try {
                        channels.dispatchOutboundOrThrow(out);
                    } catch (IllegalStateException e) {
                        System.err.println(
                            "Failed to dispatch outbound message to "
                                + out.channel() + "/" + out.chatId() + ": " + e.getMessage()
                        );
                    }

                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    System.err.println("Gateway outbound loop error: " + e.getMessage());
                }
            }
            } finally {
                stopped.countDown();
            }
        }, "jclaw-gateway-outbound");
        loop.setDaemon(true);
        loop.start();
        return new BusLoopHandle(loop, stopped);
    }

    static CronService createGatewayCronService(
            AgentLoop agent,
            MessageBus bus,
            StateManager state,
            Config config
    ) {
        Path storePath = Path.of(config.workspacePath(), "cron", "jobs.json");
        ExecTool execTool = new ExecTool(config.workspacePath(), false);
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
}
