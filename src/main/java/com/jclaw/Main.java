package com.jclaw;

import com.jclaw.agent.AgentLoop;
import com.jclaw.bus.InboundMessage;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.channels.Channel;
import com.jclaw.channels.ChannelManager;
import com.jclaw.channels.TranscriberAwareChannel;
import com.jclaw.cli.CommandHandler;
import com.jclaw.cli.InteractiveMode;
import com.jclaw.auth.AuthStore;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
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
import com.jclaw.voice.GroqTranscriber;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Scanner;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

public class Main {
    public static final String VERSION = "1.0.0";

    public static void main(String[] args) {
        if (args.length == 0) {
            printHelp();
            return;
        }

        String command = args[0].toLowerCase(Locale.ROOT);
        try {
            switch (command) {
                case "onboard" -> CommandHandler.onboard();
                case "agent" -> runAgent(args);
                case "gateway" -> runGateway();
                case "status" -> runStatus();
                case "migrate" -> runMigrate(args);
                case "auth" -> runAuth(args);
                case "cron" -> runCron(args);
                case "version", "--version", "-v" -> System.out.println("jclaw " + VERSION);
                default -> {
                    printHelp();
                    System.err.println("Unknown command: " + args[0]);
                }
            }
        } catch (IllegalArgumentException e) {
            System.err.println("Command failed: " + e.getMessage());
        } catch (Exception e) {
            System.err.println("Command failed: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private static void printHelp() {
        System.out.println("Usage: jclaw <command>");
        System.out.println();
        System.out.println("Commands:");
        System.out.println("  onboard    Initialize JClaw configuration and workspace");
        System.out.println("  agent      Run one-shot or interactive agent");
        System.out.println("  gateway    Start gateway + channels + cron + heartbeat");
        System.out.println("  status     Show status summary");
        System.out.println("  migrate    Copy config/workspace from another home");
        System.out.println("  auth       Manage provider auth metadata");
        System.out.println("  cron       Manage scheduled jobs");
        System.out.println("  version    Print version");
    }

    private static void runAgent(String[] args) throws IOException {
        AgentCommandOptions options = parseAgentCommandOptions(args);

        Config config = loadConfigRequired();
        LLMProvider provider = ProviderFactory.create(config);
        AgentLoop agent = new AgentLoop(config.workspacePath(), config, provider);
        registerAgentCronTool(agent, config);

        if (options.message() != null) {
            System.out.println(agent.processDirect(options.message(), options.sessionKey()));
            return;
        }

        InteractiveMode.run(agent, options.sessionKey());
    }

    private static void runGateway() throws IOException {
        Config config = loadConfigRequired();
        LLMProvider provider = ProviderFactory.create(config);
        ExecutionContext lifecycleContext = ExecutionContext.cancellable();

        MessageBus bus = new MessageBus();
        AgentLoop agent = new AgentLoop(config.workspacePath(), config, provider);
        agent.setMessageSendCallback((channel, chatId, content) ->
            bus.publishOutbound(new OutboundMessage(channel, chatId, content, null))
        );

        StateManager state = new StateManager(config.workspacePath());
        GatewayService gateway = new GatewayService(config, bus);
        ChannelManager channels = new ChannelManager(config, bus);
        channels.initializeChannels();
        attachVoiceTranscriber(channels, createGroqTranscriber(config));

        CronService cronService = createGatewayCronService(agent, bus, state, config);
        agent.registerCronTool(cronService);
        HeartbeatService heartbeat = createGatewayHeartbeatService(agent, bus, state, config, lifecycleContext);

        AtomicBoolean running = new AtomicBoolean(true);
        Thread inboundLoop = startInboundLoop(agent, bus, state, running, lifecycleContext);
        Thread outboundLoop = startOutboundLoop(gateway, channels, bus, running);

        Runnable stopServices = () -> {
            lifecycleContext.cancel("gateway shutdown");
            running.set(false);
            inboundLoop.interrupt();
            outboundLoop.interrupt();
            heartbeat.stop();
            cronService.shutdown();
            channels.stopAll(lifecycleContext);
            bus.close();
            gateway.stop();
        };
        Runtime.getRuntime().addShutdownHook(new Thread(stopServices, "jclaw-gateway-shutdown"));

        // Start services with explicit feedback
        try {
            gateway.start();
            System.out.println("✓ Gateway started on " + config.gateway().host() + ":" + config.gateway().port());

            channels.startAll(lifecycleContext);
            int runningChannels = channels.getRunningCount();
            if (runningChannels > 0) {
                System.out.println("✓ Channels started (" + runningChannels + " running)");
            } else {
                System.out.println("⚠ No channels enabled");
            }

            cronService.start();
            int cronJobs = cronService.listJobs().size();
            long enabledJobs = cronService.listJobs().stream().filter(CronJob::enabled).count();
            System.out.println("✓ Cron service started (" + cronJobs + " jobs, " + enabledJobs + " enabled)");

            heartbeat.start();
            System.out.println("✓ Heartbeat service started");

            System.out.println("\nAll services running. Press Ctrl+C to stop.");
        } catch (Exception e) {
            System.err.println("Failed to start services: " + e.getMessage());
            e.printStackTrace();
            stopServices.run();
            System.exit(1);
        }

        try {
            while (running.get()) {
                Thread.sleep(1000);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running.set(false);
        } finally {
            System.out.println("\nShutting down...");
            stopServices.run();
            System.out.println("✓ All services stopped");
        }
    }

    private static Thread startInboundLoop(
        AgentLoop agent,
        MessageBus bus,
        StateManager state,
        AtomicBoolean running,
        ExecutionContext lifecycleContext
    ) {
        Thread loop = new Thread(() -> {
            while (running.get()) {
                try {
                    InboundMessage in = bus.consumeInbound(1, TimeUnit.SECONDS);
                    if (in == null || in.channel() == null || in.chatId() == null) {
                        continue;
                    }
                    if (in.content() == null || in.content().isBlank()) {
                        continue;
                    }

                    String session = in.sessionKey();
                    if (session == null || session.isBlank()) {
                        session = in.channel() + ":" + in.chatId();
                    }

                    if (shouldRecordLastChannel(in.channel())) {
                        // Update state (last channel/chat) - log errors but continue processing
                        try {
                            state.setLastChannel(in.channel());
                            state.setLastChatID(in.chatId());
                        } catch (Exception e) {
                            System.err.println("Failed to save state: " + e.getMessage());
                            // Continue processing - state update failure shouldn't block message handling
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
                        bus.publishOutbound(new OutboundMessage(in.channel(), in.chatId(), response, null));
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    System.err.println("Gateway message loop error: " + e.getMessage());
                }
            }
        }, "jclaw-gateway-inbound");
        loop.setDaemon(true);
        loop.start();
        return loop;
    }

    /**
     * Start single outbound consumer for Gateway and channel delivery.
     */
    private static Thread startOutboundLoop(
        GatewayService gateway,
        ChannelManager channels,
        MessageBus bus,
        AtomicBoolean running
    ) {
        Thread loop = new Thread(() -> {
            while (running.get()) {
                try {
                    OutboundMessage out = bus.subscribeOutbound(1, TimeUnit.SECONDS);
                    if (out == null) {
                        continue;
                    }

                    // Route WebSocket responses back to clients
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

                    // HTTP/CLI messages are fire-and-forget.
                    // All channel delivery goes through this single outbound consumer.
                    channels.dispatchOutbound(out);

                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    System.err.println("Gateway outbound loop error: " + e.getMessage());
                }
            }
        }, "jclaw-gateway-outbound");
        loop.setDaemon(true);
        loop.start();
        return loop;
    }

    private static CronService createGatewayCronService(
        AgentLoop agent,
        MessageBus bus,
        StateManager state,
        Config config
    ) {
        Path storePath = Path.of(config.workspacePath(), "cron", "jobs.json");
        ExecTool execTool = new ExecTool(config.workspacePath(), false);
        return new CronService(storePath.toString(), job ->
            executeCronJob(agent, bus, state, execTool, job)
        );
    }

    private static CronService createAgentCronService(AgentLoop agent, Config config) {
        Path storePath = Path.of(config.workspacePath(), "cron", "jobs.json");
        ExecTool execTool = new ExecTool(config.workspacePath(), false);
        return new CronService(storePath.toString(), job ->
            executeCronJob(agent, null, null, execTool, job)
        );
    }

    private static void registerAgentCronTool(AgentLoop agent, Config config) {
        if (agent == null || config == null) {
            return;
        }
        agent.registerCronTool(createAgentCronService(agent, config));
    }

    private static GroqTranscriber createGroqTranscriber(Config config) {
        if (config == null || config.providers() == null || config.providers().groq() == null) {
            return null;
        }
        String apiKey = config.providers().groq().apiKey();
        if (!hasText(apiKey)) {
            return null;
        }
        return new GroqTranscriber(apiKey);
    }

    private static void attachVoiceTranscriber(ChannelManager channels, GroqTranscriber transcriber) {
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

    private static String resolveCronPayload(CronJob job) {
        if (job.payload() == null) {
            return null;
        }
        if (job.payload().message() != null && !job.payload().message().isBlank()) {
            return job.payload().message();
        }
        return null;
    }

    private static String executeCronJob(
        AgentLoop agent,
        MessageBus bus,
        StateManager state,
        ExecTool execTool,
        CronJob job
    ) {
        CronJob.CronPayload payload = job.payload();
        if (payload == null) {
            return "Cron job missing payload";
        }

        String channel = pickDeliveryChannel(state, payload.channel());
        String to = pickDeliveryTo(state, payload.to());
        if (channel == null || channel.isBlank()) {
            channel = "cli";
        }
        if (to == null || to.isBlank()) {
            to = "direct";
        }

        if (payload.command() != null && !payload.command().isBlank()) {
            ToolResult commandResult = execTool.execute(Map.of("command", payload.command()));
            String message = !commandResult.isError()
                ? "Scheduled command '" + payload.command() + "' executed:\n" + commandResult.forLLM()
                : "Error executing scheduled command '" + payload.command() + "': " + commandResult.forLLM();
            if (bus != null) {
                bus.publishOutbound(new OutboundMessage(channel, to, message, null));
            }
            return message;
        }

        String message = resolveCronPayload(job);
        if (message == null || message.isBlank()) {
            return "Cron job missing message";
        }

        if (payload.deliver()) {
            if (bus != null) {
                bus.publishOutbound(new OutboundMessage(channel, to, message, null));
                return message;
            }
            return agent.processDirect(message, "cron:" + job.id());
        }

        return agent.processDirect(message, "cron:" + job.id());
    }

    private static String pickDeliveryChannel(StateManager state, String configuredChannel) {
        if (configuredChannel != null && !configuredChannel.isBlank()) {
            return configuredChannel;
        }
        return state != null ? state.getLastChannel() : null;
    }

    private static String pickDeliveryTo(StateManager state, String configuredTo) {
        if (configuredTo != null && !configuredTo.isBlank()) {
            return configuredTo;
        }
        return state != null ? state.getLastChatID() : null;
    }

    private static HeartbeatService createGatewayHeartbeatService(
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
                    if (response == null || response.isBlank() || "HEARTBEAT_OK".equalsIgnoreCase(response.strip())) {
                        return ToolResult.silent("Heartbeat OK");
                    }
                    return ToolResult.user(response);
                } catch (Exception e) {
                    return ToolResult.error("Heartbeat error: " + e.getMessage(), e);
                }
            }
        );
        service.setMessageBus(bus);
        service.setStateManager(state);
        return service;
    }

    private static boolean shouldRecordLastChannel(String channel) {
        if (channel == null || channel.isBlank()) {
            return false;
        }
        String normalized = channel.toLowerCase(Locale.ROOT);
        return !normalized.equals("cli")
            && !normalized.equals("system")
            && !normalized.equals("subagent");
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static void runStatus() {
        Path configPath = ConfigLoader.getDefaultConfigPath();
        if (!Files.exists(configPath)) {
            System.out.println("Config missing: " + configPath);
            return;
        }

        try {
            Config config = ConfigLoader.load(configPath);
            System.out.println("jclaw " + VERSION);
            System.out.println("Config: " + configPath);
            System.out.println("Workspace: " + config.workspacePath());
            System.out.println("Gateway: " + config.gateway().host() + ":" + config.gateway().port());
            System.out.println("Default provider: " + config.agents().defaults().provider());

            if (config.providers() != null) {
                System.out.println("Provider auth:");
                printProviderAuth("anthropic", config.providers().anthropic());
                printProviderAuth("openai", config.providers().openai());
                printProviderAuth("openrouter", config.providers().openrouter());
                printProviderAuth("groq", config.providers().groq());
                printProviderAuth("zhipu", config.providers().zhipu());
                printProviderAuth("gemini", config.providers().gemini());
                printProviderAuth("vllm", config.providers().vllm());
            }

            if (config.channels() != null) {
                System.out.println("Channels:");
                System.out.println("  telegram: " + (config.channels().telegram() != null && config.channels().telegram().enabled()));
                System.out.println("  discord: " + (config.channels().discord() != null && config.channels().discord().enabled()));
                System.out.println("  slack: " + (config.channels().slack() != null && config.channels().slack().enabled()));
            }

            Path heartbeatFile = Path.of(config.workspacePath(), "HEARTBEAT.md");
            System.out.println("Heartbeat file: " + heartbeatFile + " (" + (Files.exists(heartbeatFile) ? "present" : "missing") + ")");
            Path cronStore = Path.of(config.workspacePath(), "cron", "jobs.json");
            System.out.println("Cron store: " + cronStore + " (" + (Files.exists(cronStore) ? "present" : "missing") + ")");
        } catch (IOException e) {
            System.err.println("Failed to load config: " + e.getMessage());
        }
    }

    private static void printProviderAuth(String name, Config.ProviderInfo provider) {
        if (provider == null) {
            return;
        }
        boolean hasCredential = provider.apiKey() != null && !provider.apiKey().isBlank() || AuthStore.hasCredential(name);
        String key = hasCredential ? "set" : "not set";
        String method = provider.authMethod() == null || provider.authMethod().isBlank() ? "-" : provider.authMethod();
        System.out.println("  " + name + ": key=" + key + ", method=" + method);
    }

    private static void runMigrate(String[] args) {
        Path sourceHome = expandHome("~/.openclaw");
        Path targetHome = expandHome("~/.jclaw");
        boolean dryRun = false;
        boolean force = false;
        boolean configOnly = false;
        boolean workspaceOnly = false;

        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "--dry-run" -> dryRun = true;
                case "--force" -> force = true;
                case "--config-only" -> configOnly = true;
                case "--workspace-only" -> workspaceOnly = true;
                case "--source-home", "--openclaw-home" -> {
                    if (i + 1 < args.length) {
                        sourceHome = expandHome(args[i + 1]);
                        i++;
                    }
                }
                case "--target-home", "--picoclaw-home" -> {
                    if (i + 1 < args.length) {
                        targetHome = expandHome(args[i + 1]);
                        i++;
                    }
                }
                case "-h", "--help" -> {
                    printMigrateHelp();
                    return;
                }
                default -> throw new IllegalArgumentException("Unknown flag: " + args[i]);
            }
        }

        if (configOnly && workspaceOnly) {
            throw new IllegalArgumentException("Cannot use --config-only and --workspace-only together");
        }

        if (!dryRun && !force) {
            System.out.println("Source: " + sourceHome);
            System.out.println("Target: " + targetHome);
            System.out.print("Proceed? (y/n): ");
            String confirm = new Scanner(System.in).nextLine();
            if (!"y".equalsIgnoreCase(confirm.trim())) {
                System.out.println("Aborted.");
                return;
            }
        }

        try {
            Path sourceConfigPath = sourceHome.resolve("config.json");
            Path targetConfigPath = targetHome.resolve("config.json");
            Path sourceWorkspace = resolveWorkspaceFromConfigOrDefault(sourceHome, sourceConfigPath, sourceHome.resolve("workspace"));
            Path targetWorkspace = resolveWorkspaceFromConfigOrDefault(targetHome, targetConfigPath, targetHome.resolve("workspace"));

            if (!workspaceOnly) {
                copyPath(sourceConfigPath, targetConfigPath, dryRun);
            }
            if (!configOnly) {
                copyPath(sourceWorkspace, targetWorkspace, dryRun);
            }

            if (!dryRun) {
                System.out.println("Migration complete");
            } else {
                System.out.println("Migration dry run complete");
            }
        } catch (Exception e) {
            throw new RuntimeException("Migration failed: " + e.getMessage(), e);
        }
    }

    private static Path resolveWorkspaceFromConfigOrDefault(
        Path homePath,
        Path configPath,
        Path defaultWorkspace
    ) {
        try {
            if (Files.exists(configPath)) {
                Config loaded = ConfigLoader.load(configPath);
                return Path.of(loaded.workspacePath());
            }
        } catch (Exception e) {
            System.out.println("Warning: could not parse config, using " + defaultWorkspace);
        }
        return defaultWorkspace;
    }

    private static void copyPath(Path source, Path target, boolean dryRun) throws IOException {
        if (!Files.exists(source)) {
            System.out.println("Skip missing path: " + source);
            return;
        }
        if (dryRun) {
            System.out.println("DRY RUN: would copy " + source + " -> " + target);
            return;
        }

        Files.createDirectories(target);
        try (Stream<Path> stream = Files.walk(source)) {
            stream.forEach(path -> {
                try {
                    Path relative = source.relativize(path);
                    Path destination = target.resolve(relative);
                    if (Files.isDirectory(path)) {
                        Files.createDirectories(destination);
                    } else {
                        Files.createDirectories(destination.getParent());
                        Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (IOException e) {
                    throw new RuntimeException("Failed copying: " + path, e);
                }
            });
        }
        System.out.println("Copied " + source + " -> " + target);
    }

    private static void printMigrateHelp() {
        System.out.println("Usage: jclaw migrate [options]");
        System.out.println("  --dry-run");
        System.out.println("  --force");
        System.out.println("  --config-only");
        System.out.println("  --workspace-only");
        System.out.println("  --source-home <path>  (default ~/.openclaw)");
        System.out.println("  --target-home <path>  (default ~/.jclaw)");
    }

    private static void runAuth(String[] args) throws IOException {
        if (args.length < 2 || "--help".equals(args[1]) || "-h".equals(args[1])) {
            printAuthHelp();
            return;
        }

        Config config = loadConfigRequired();
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "status" -> {
                System.out.println("Auth status:");
                printProviderAuth("anthropic", config.providers() == null ? null : config.providers().anthropic());
                printProviderAuth("openai", config.providers() == null ? null : config.providers().openai());
                printProviderAuth("openrouter", config.providers() == null ? null : config.providers().openrouter());
                printProviderAuth("groq", config.providers() == null ? null : config.providers().groq());
                printProviderAuth("zhipu", config.providers() == null ? null : config.providers().zhipu());
                printProviderAuth("gemini", config.providers() == null ? null : config.providers().gemini());
                printProviderAuth("vllm", config.providers() == null ? null : config.providers().vllm());
            }
            case "login" -> {
                String provider = null;
                String token = null;
                String method = "token";
                String accountId = null;
                for (int i = 2; i < args.length; i++) {
                    switch (args[i]) {
                        case "--provider", "-p" -> {
                            if (i + 1 < args.length) {
                                provider = args[i + 1];
                                i++;
                            }
                        }
                        case "--token" -> {
                            if (i + 1 < args.length) {
                                token = args[i + 1];
                                i++;
                            }
                        }
                        case "--method" -> {
                            if (i + 1 < args.length) {
                                method = args[i + 1];
                                i++;
                            }
                        }
                        case "--account-id" -> {
                            if (i + 1 < args.length) {
                                accountId = args[i + 1];
                                i++;
                            }
                        }
                    }
                }

                if (provider == null) {
                    throw new IllegalArgumentException("auth login requires --provider");
                }

                if (token == null || token.isBlank()) {
                    System.out.print("Token for " + provider + ": ");
                    token = new Scanner(System.in).nextLine();
                }
                if (token == null || token.isBlank()) {
                    throw new IllegalArgumentException("Token is required");
                }

                Config updated = setProviderCredentials(config, provider, token, method);
                String p = provider.toLowerCase(Locale.ROOT);
                if ("openai".equals(p) || "anthropic".equals(p)) {
                    AuthStore.saveCredential(
                        p,
                        new AuthStore.AuthCredential(token, method, accountId, null, null)
                    );
                }
                ConfigLoader.save(ConfigLoader.getDefaultConfigPath(), updated);
                System.out.println("Set credentials for " + provider);
            }
            case "logout" -> {
                String provider = null;
                for (int i = 2; i < args.length; i++) {
                    if (("--provider".equals(args[i]) || "-p".equals(args[i])) && i + 1 < args.length) {
                        provider = args[i + 1];
                        i++;
                    }
                }

                Config updated;
                if (provider == null) {
                    updated = clearAllProviderCredentials(config);
                    AuthStore.deleteAll();
                    System.out.println("Cleared credentials for all providers");
                } else {
                    updated = setProviderCredentials(config, provider, null, null);
                    String p = provider.toLowerCase(Locale.ROOT);
                    if ("openai".equals(p) || "anthropic".equals(p)) {
                        AuthStore.deleteCredential(p);
                    }
                    System.out.println("Cleared credentials for " + provider);
                }
                ConfigLoader.save(ConfigLoader.getDefaultConfigPath(), updated);
            }
            default -> printAuthHelp();
        }
    }

    private static void printAuthHelp() {
        System.out.println("auth status");
        System.out.println("auth login --provider <name> --token <value> [--method <token|oauth>] [--account-id <id>]");
        System.out.println("auth logout [--provider <name>]");
        System.out.println("Supported providers: anthropic, openai, openrouter, groq, zhipu, gemini, vllm");
    }

    private static Config setProviderCredentials(
        Config config,
        String providerName,
        String apiKey,
        String authMethod
    ) {
        String p = providerName.toLowerCase(Locale.ROOT);
        Config.ProvidersConfig existing = config.providers() == null
            ? new Config.ProvidersConfig(null, null, null, null, null, null, null)
            : config.providers();

        Config.ProviderInfo anthropic = existing.anthropic();
        Config.ProviderInfo openai = existing.openai();
        Config.ProviderInfo openrouter = existing.openrouter();
        Config.ProviderInfo groq = existing.groq();
        Config.ProviderInfo zhipu = existing.zhipu();
        Config.ProviderInfo gemini = existing.gemini();
        Config.ProviderInfo vllm = existing.vllm();

        switch (p) {
            case "anthropic" -> anthropic = new Config.ProviderInfo(apiKey, base(anthropic), authMethod);
            case "openai" -> openai = new Config.ProviderInfo(apiKey, base(openai), authMethod);
            case "openrouter" -> openrouter = new Config.ProviderInfo(apiKey, base(openrouter), authMethod);
            case "groq" -> groq = new Config.ProviderInfo(apiKey, base(groq), authMethod);
            case "zhipu" -> zhipu = new Config.ProviderInfo(apiKey, base(zhipu), authMethod);
            case "gemini" -> gemini = new Config.ProviderInfo(apiKey, base(gemini), authMethod);
            case "vllm" -> vllm = new Config.ProviderInfo(apiKey, base(vllm), authMethod);
            default -> throw new IllegalArgumentException("Unsupported provider: " + providerName);
        }

        return new Config(
            config.agents(),
            config.channels(),
            new Config.ProvidersConfig(anthropic, openai, openrouter, groq, zhipu, gemini, vllm),
            config.gateway(),
            config.tools(),
            config.heartbeat(),
            config.devices()
        );
    }

    private static String base(Config.ProviderInfo provider) {
        return provider == null ? null : provider.apiBase();
    }

    private static Config clearAllProviderCredentials(Config config) {
        Config.ProvidersConfig existing = config.providers();
        return new Config(
            config.agents(),
            config.channels(),
            new Config.ProvidersConfig(
                new Config.ProviderInfo(null, existing == null ? null : existing.anthropic() != null ? existing.anthropic().apiBase() : null, null),
                new Config.ProviderInfo(null, existing == null ? null : existing.openai() != null ? existing.openai().apiBase() : null, null),
                new Config.ProviderInfo(null, existing == null ? null : existing.openrouter() != null ? existing.openrouter().apiBase() : null, null),
                new Config.ProviderInfo(null, existing == null ? null : existing.groq() != null ? existing.groq().apiBase() : null, null),
                new Config.ProviderInfo(null, existing == null ? null : existing.zhipu() != null ? existing.zhipu().apiBase() : null, null),
                new Config.ProviderInfo(null, existing == null ? null : existing.gemini() != null ? existing.gemini().apiBase() : null, null),
                new Config.ProviderInfo(null, existing == null ? null : existing.vllm() != null ? existing.vllm().apiBase() : null, null)
            ),
            config.gateway(),
            config.tools(),
            config.heartbeat(),
            config.devices()
        );
    }

    private static void runCron(String[] args) {
        if (args.length < 2 || "-h".equals(args[1]) || "--help".equals(args[1])) {
            printCronHelp();
            return;
        }

        Config config = loadConfigOrThrow();
        String storePath = Path.of(config.workspacePath(), "cron", "jobs.json").toString();
        CronService cron = new CronService(storePath, job -> "cli");

        try {
            switch (args[1].toLowerCase(Locale.ROOT)) {
                case "list" -> runCronList(cron);
                case "add" -> runCronAdd(cron, args);
                case "remove" -> {
                    if (args.length < 3) {
                        System.out.println("Usage: jclaw cron remove <jobId>");
                    } else {
                        runCronRemove(cron, args[2]);
                    }
                }
                case "enable" -> {
                    if (args.length < 3) {
                        System.out.println("Usage: jclaw cron enable <jobId>");
                    } else {
                        setCronEnabled(cron, args[2], true);
                    }
                }
                case "disable" -> {
                    if (args.length < 3) {
                        System.out.println("Usage: jclaw cron disable <jobId>");
                    } else {
                        setCronEnabled(cron, args[2], false);
                    }
                }
                default -> printCronHelp();
            }
        } finally {
            cron.shutdown();
        }
    }

    private static void runCronList(CronService cron) {
        List<CronJob> jobs = cron.listJobs();
        if (jobs.isEmpty()) {
            System.out.println("No jobs.");
            return;
        }
        for (CronJob job : jobs) {
            System.out.println(job.id() + " | " + job.name() + " | " + (job.enabled() ? "enabled" : "disabled"));
            System.out.println("  payload: " + resolveCronPayload(job));
            if (job.payload() != null && job.payload().command() != null && !job.payload().command().isBlank()) {
                System.out.println("  command: " + job.payload().command());
            }
            if (job.payload() != null && job.payload().deliver()) {
                String deliveryChannel = job.payload().channel() == null ? "<auto>" : job.payload().channel();
                String deliveryTo = job.payload().to() == null ? "<auto>" : job.payload().to();
                System.out.println("  deliver: " + job.payload().deliver() + " to " + deliveryChannel + "/" + deliveryTo);
            } else {
                System.out.println("  deliver: false");
            }
            if (job.schedule() != null) {
                System.out.println("  kind: " + job.schedule().kind());
                if (job.schedule().expr() != null) {
                    System.out.println("  expr: " + job.schedule().expr());
                }
                if (job.schedule().everyMs() != null) {
                    System.out.println("  everyMs: " + job.schedule().everyMs());
                }
            }
            if (job.state() != null) {
                System.out.println("  nextRunMs: " + job.state().nextRunAtMs());
            }
        }
    }

    private static void runCronAdd(CronService cron, String[] args) {
        String name = null;
        String message = null;
        String command = null;
        Integer everySeconds = null;
        Integer atSeconds = null;
        String cronExpr = null;
        String channel = null;
        String to = null;
        boolean deleteAfterRun = false;
        boolean deliver = false;

        for (int i = 2; i < args.length; i++) {
            switch (args[i]) {
                case "--name", "-n" -> {
                    if (i + 1 < args.length) {
                        name = args[i + 1];
                        i++;
                    }
                }
                case "--message", "-m" -> {
                    if (i + 1 < args.length) {
                        message = args[i + 1];
                        i++;
                    }
                }
                case "--command", "-c" -> {
                    if (i + 1 < args.length) {
                        command = args[i + 1];
                        i++;
                    }
                }
                case "--every", "-e" -> {
                    if (i + 1 < args.length) {
                        everySeconds = Integer.parseInt(args[i + 1]);
                        i++;
                    }
                }
                case "--at" -> {
                    if (i + 1 < args.length) {
                        atSeconds = Integer.parseInt(args[i + 1]);
                        i++;
                    }
                }
                case "--cron" -> {
                    if (i + 1 < args.length) {
                        cronExpr = args[i + 1];
                        i++;
                    }
                }
                case "--channel" -> {
                    if (i + 1 < args.length) {
                        channel = args[i + 1];
                        i++;
                    }
                }
                case "--to" -> {
                    if (i + 1 < args.length) {
                        to = args[i + 1];
                        i++;
                    }
                }
                case "--deliver", "-d" -> deliver = true;
                case "--delete-after-run" -> deleteAfterRun = true;
            }
        }

        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("cron add requires --name");
        }
        if ((message == null || message.isBlank()) && (command == null || command.isBlank())) {
            throw new IllegalArgumentException("cron add requires --message or --command");
        }
        if (atSeconds == null && everySeconds == null && (cronExpr == null || cronExpr.isBlank())) {
            throw new IllegalArgumentException("cron add requires one of --at, --every, or --cron");
        }

        CronJob job = cron.addJob(
            name,
            message,
            command,
            deliver,
            channel,
            to,
            atSeconds,
            everySeconds,
            cronExpr,
            deleteAfterRun
        );
        System.out.println("Added job " + job.id());
        System.out.println("enabled: " + job.enabled());
    }

    private static void runCronRemove(CronService cron, String id) {
        if (cron.removeJob(id)) {
            System.out.println("Removed job " + id);
        } else {
            System.out.println("Job not found: " + id);
        }
    }

    private static void setCronEnabled(CronService cron, String id, boolean enabled) {
        if (cron.setJobEnabled(id, enabled)) {
            System.out.println((enabled ? "Enabled " : "Disabled ") + "job " + id);
        } else {
            System.out.println("Job not found: " + id);
        }
    }

    private static void printCronHelp() {
        System.out.println("cron list");
        System.out.println("cron add --name <name> [--message <text> | --command <text>] [--at <sec> | --every <sec> | --cron <expr>] [--deliver]");
        System.out.println("  --command <text>        Run as scheduled shell command");
        System.out.println("  --channel <name>        Channel target for delivery");
        System.out.println("  --to <id>               Recipient id for delivery");
        System.out.println("cron remove <id>");
        System.out.println("cron enable <id>");
        System.out.println("cron disable <id>");
    }

    private static Config loadConfigRequired() throws IOException {
        return ConfigLoader.load(ConfigLoader.getDefaultConfigPath());
    }

    private static Config loadConfigOrThrow() {
        try {
            return loadConfigRequired();
        } catch (IOException e) {
            throw new RuntimeException("Config missing. Run `jclaw onboard` first.");
        }
    }

    private static Path expandHome(String value) {
        if (value == null) {
            return Path.of(System.getProperty("user.home"));
        }
        if ("~".equals(value)) {
            return Path.of(System.getProperty("user.home"));
        }
        if (value.startsWith("~/") || value.startsWith("~\\")) {
            return Path.of(System.getProperty("user.home"), value.substring(2));
        }
        return Path.of(value);
    }

    private static AgentCommandOptions parseAgentCommandOptions(String[] args) {
        String message = null;
        String sessionKey = "cli:default";

        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--message", "-m" -> {
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException(arg + " requires a value");
                    }
                    message = args[++i];
                }
                case "--session", "-s" -> {
                    if (i + 1 >= args.length) {
                        throw new IllegalArgumentException(arg + " requires a value");
                    }
                    sessionKey = args[++i];
                }
                default -> {
                    if (arg.startsWith("-")) {
                        throw new IllegalArgumentException("Unknown option for agent: " + arg);
                    }
                    throw new IllegalArgumentException("Unexpected argument for agent: " + arg);
                }
            }
        }

        return new AgentCommandOptions(message, sessionKey);
    }

    private record AgentCommandOptions(String message, String sessionKey) {}
}
