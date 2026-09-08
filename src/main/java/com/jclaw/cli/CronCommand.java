package com.jclaw.cli;

import com.jclaw.agent.AgentLoop;
import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.jclaw.cron.CronJob;
import com.jclaw.cron.CronService;
import com.jclaw.state.StateManager;
import com.jclaw.tools.ExecTool;
import com.jclaw.tools.ToolResult;
import com.jclaw.util.TextUtils;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class CronCommand {

    private CronCommand() {}

    public static void run(String[] args) {
        if (args.length < 2 || "-h".equals(args[1]) || "--help".equals(args[1])) {
            printHelp();
            return;
        }

        Config config = CliUtils.loadConfigOrThrow();
        // Persist schedule metadata under workspace/cron/jobs.json to survive restarts.
        String storePath = Path.of(config.workspacePath(), "cron", "jobs.json").toString();
        CronService cron = new CronService(storePath, job -> "cli");

        try {
            switch (args[1].toLowerCase(Locale.ROOT)) {
                case "list" -> runList(cron);
                case "add" -> runAdd(cron, config, args);
                case "remove" -> {
                    if (args.length < 3) {
                        System.out.println("Usage: jclaw cron remove <jobId>");
                    } else {
                        runRemove(cron, args[2]);
                    }
                }
                case "enable" -> {
                    if (args.length < 3) {
                        System.out.println("Usage: jclaw cron enable <jobId>");
                    } else {
                        setEnabled(cron, args[2], true);
                    }
                }
                case "disable" -> {
                    if (args.length < 3) {
                        System.out.println("Usage: jclaw cron disable <jobId>");
                    } else {
                        setEnabled(cron, args[2], false);
                    }
                }
                default -> printHelp();
            }
        } finally {
            cron.shutdown();
        }
    }

    // --- Shared cron job execution (used by GatewayCommand and AgentCommand) ---

    public static String executeCronJob(AgentLoop agent, MessageBus bus, StateManager state, CronJob job) {
        return executeCronJob(agent, bus, state, null, job);
    }

    /** Compatibility overload: the legacy executor is deliberately never invoked. */
    public static String executeCronJob(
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
            if (agent == null) return "Error executing scheduled command: authorized runtime is not configured";
            String command = payload.command();
            ToolResult commandResult = agent.executeScheduledCommand(job);
            if (commandResult == null) return "Error executing scheduled command: runtime returned no result";
            String message = commandResult.isError()
                ? "Error executing scheduled command '" + command + "': " + commandResult.forLLM()
                : Boolean.TRUE.equals(commandResult.metadata().get("dry_run"))
                    ? commandResult.forLLM()
                    : "Scheduled command '" + command + "' executed:\n" + commandResult.forLLM();
            if (bus != null) {
                bus.publishOutboundOrThrow(new OutboundMessage(channel, to, message, null, null));
            }
            return message;
        }

        String message = resolveCronPayload(job);
        if (message == null || message.isBlank()) {
            return "Cron job missing message";
        }

        if (payload.deliver()) {
            // deliver=true means enqueue on outbound bus (if available) instead of local processDirect.
            if (bus != null) {
                bus.publishOutboundOrThrow(new OutboundMessage(channel, to, message, null, null));
                return message;
            }
            return processScheduledMessage(agent, job, message);
        }

        return processScheduledMessage(agent, job, message);
    }

    private static String processScheduledMessage(AgentLoop agent, CronJob job, String message) {
        var payload = job.payload();
        if (payload.capabilities() == null) return agent.processDirect(message, "cron:" + job.id());
        return agent.processDirect(message, "cron:" + job.id(), com.jclaw.runtime.ExecutionContext.none()
            .withCapabilities(payload.capabilities(), payload.activeSkill()));
    }

    public static String resolveCronPayload(CronJob job) {
        if (job.payload() == null) {
            return null;
        }
        if (job.payload().message() != null && !job.payload().message().isBlank()) {
            return job.payload().message();
        }
        return null;
    }

    public static String pickDeliveryChannel(StateManager state, String configuredChannel) {
        if (TextUtils.hasText(configuredChannel)) {
            return configuredChannel;
        }
        // Fallback to current state when command didn't explicitly pass a channel.
        return state != null ? state.getLastChannel() : null;
    }

    public static String pickDeliveryTo(StateManager state, String configuredTo) {
        if (TextUtils.hasText(configuredTo)) {
            return configuredTo;
        }
        if (state == null) {
            return null;
        }
        // Fallback to the last known chat target for background runs without overrides.
        String lastChatId = state.getLastChatID();
        return lastChatId == null || lastChatId.isBlank() ? null : lastChatId;
    }

    // --- CLI subcommands ---

    private static void runList(CronService cron) {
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

    private static void runAdd(CronService cron, Config config, String[] args) {
        String name = null;
        String message = null;
        String command = null;
        Integer everySeconds = null;
        Integer atSeconds = null;
        String cronExpr = null;
        String channel = null;
        String to = null;
        boolean deleteAfterRun = false;
        ExecTool execTool = new ExecTool(config.workspacePath(), true);
        boolean deliver = false;

        for (int i = 2; i < args.length; i++) {
            switch (args[i]) {
                case "--name", "-n" -> {
                    name = CliUtils.parseStringArg(args, i, args[i]);
                    i++;
                }
                case "--message", "-m" -> {
                    message = CliUtils.parseStringArg(args, i, args[i]);
                    i++;
                }
                case "--command", "-c" -> {
                    command = CliUtils.parseStringArg(args, i, args[i]);
                    i++;
                }
                case "--every", "-e" -> {
                    everySeconds = CliUtils.parsePositiveInt(args, i, "--every");
                    i++;
                }
                case "--at" -> {
                    atSeconds = CliUtils.parseNonNegativeInt(args, i, "--at");
                    i++;
                }
                case "--cron" -> {
                    cronExpr = CliUtils.parseStringArg(args, i, args[i]);
                    i++;
                }
                case "--channel" -> {
                    channel = CliUtils.parseStringArg(args, i, args[i]);
                    i++;
                }
                case "--to" -> {
                    to = CliUtils.parseStringArg(args, i, args[i]);
                    i++;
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
        if (command != null && !command.isBlank()) {
            String validationError = execTool.validateCommand(command);
            if (validationError != null) throw new IllegalArgumentException(validationError);
            try {
                var engine = new com.jclaw.security.ActionPolicyEngine(
                    new com.jclaw.security.ActionPolicyLoader().loadForWorkspace(Path.of(config.workspacePath())), Path.of(config.workspacePath()));
                var admission = engine.evaluateWithBudget("exec", Map.of("command", command), null);
                if (admission.decision() == com.jclaw.security.ActionDecision.DENY)
                    throw new CliSecurityFailureException("Scheduled command denied: " + admission.reason());
                if (admission.decision() == com.jclaw.security.ActionDecision.DRY_RUN) {
                    System.out.println("Dry-run: job not scheduled (" + admission.reason() + ")");
                    return;
                }
            } catch (java.io.IOException e) { throw new CliSecurityFailureException("Cannot authorize scheduled command", e); }
        }
        if (atSeconds == null && everySeconds == null && (cronExpr == null || cronExpr.isBlank())) {
            throw new IllegalArgumentException("cron add requires one of --at, --every, or --cron");
        }
        int scheduleCount = (atSeconds != null ? 1 : 0)
            + (everySeconds != null ? 1 : 0)
            + ((cronExpr != null && !cronExpr.isBlank()) ? 1 : 0);
        // Enforce exactly one schedule style to avoid ambiguous "next run" interpretation.
        if (scheduleCount > 1) {
            throw new IllegalArgumentException("only one of --at, --every, or --cron is allowed");
        }
        if (deleteAfterRun && atSeconds == null) {
            // delete-after-run only applies to one-shot (at) jobs, not recurring schedules.
            throw new IllegalArgumentException("--delete-after-run is only valid with --at");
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

    private static void runRemove(CronService cron, String id) {
        if (cron.removeJob(id)) {
            System.out.println("Removed job " + id);
        } else {
            System.out.println("Job not found: " + id);
        }
    }

    private static void setEnabled(CronService cron, String id, boolean enabled) {
        if (cron.setJobEnabled(id, enabled)) {
            System.out.println((enabled ? "Enabled " : "Disabled ") + "job " + id);
        } else {
            System.out.println("Job not found: " + id);
        }
    }

    static void printHelp() {
        System.out.println("cron list");
        System.out.println("cron add --name <name> [--message <text> | --command <text>] [--at <sec> | --every <sec> | --cron <expr>] [--deliver]");
        System.out.println("  --command <text>        Run as scheduled shell command");
        System.out.println("  --delete-after-run      Remove at-jobs after first successful run");
        System.out.println("  --channel <name>        Channel target for delivery");
        System.out.println("  --to <id>               Recipient id for delivery");
        System.out.println("cron remove <id>");
        System.out.println("cron enable <id>");
        System.out.println("cron disable <id>");
    }
}
