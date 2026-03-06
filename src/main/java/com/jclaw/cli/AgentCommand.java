package com.jclaw.cli;

import com.jclaw.agent.AgentLoop;
import com.jclaw.config.Config;
import com.jclaw.cron.CronService;
import com.jclaw.providers.LLMProvider;
import com.jclaw.providers.ProviderFactory;
import com.jclaw.tools.ExecTool;
import com.jclaw.util.ConsoleOutputSanitizer;

import java.nio.file.Path;

public final class AgentCommand {

    private AgentCommand() {}

    public static void run(String[] args) {
        CliUtils.AgentCommandOptions options = CliUtils.parseAgentCommandOptions(args);
        if (options.debug()) {
            CliUtils.enableDebugMode();
        }

        StartupShutdownCoordinator lifecycleCoordinator = new StartupShutdownCoordinator("agent");
        Runtime.getRuntime().addShutdownHook(new Thread(
            lifecycleCoordinator::shutdown,
            "jclaw-agent-shutdown"
        ));

        boolean startupComplete = false;
        try {
            Config config = CliUtils.loadConfigOrThrow();
            LLMProvider provider = ProviderFactory.create(config);
            lifecycleCoordinator.register(ProviderFactory::shutdownExecutors);

            AgentLoop agent = new AgentLoop(config.workspacePath(), config, provider);
            lifecycleCoordinator.register(agent::shutdown);
            CronService cronService = registerAgentCronTool(agent, config);
            if (cronService != null) {
                lifecycleCoordinator.register(cronService::shutdown);
            }
            startupComplete = true;

            if (options.message() != null) {
                System.out.println(
                    ConsoleOutputSanitizer.sanitizeForAssistantSummary(agent.processDirect(
                        options.message(),
                        options.sessionKey()
                    ))
                );
                return;
            }

            InteractiveMode.run(agent, options.sessionKey());
        } catch (Exception e) {
            if (!startupComplete) {
                throw new StartupFailureException("agent", "initialization", e);
            }
            throw e;
        } finally {
            try {
                lifecycleCoordinator.shutdown();
            } catch (Exception shutdownFailure) {
                System.err.println(
                    ConsoleOutputSanitizer.sanitize("[warn] Agent shutdown coordinator failed: " + shutdownFailure.getMessage())
                );
            }
            System.out.println(ConsoleOutputSanitizer.sanitize("[ok] Agent stopped"));
        }
    }

    private static CronService createAgentCronService(AgentLoop agent, Config config) {
        Path storePath = Path.of(config.workspacePath(), "cron", "jobs.json");
        ExecTool execTool = new ExecTool(config.workspacePath(), true);
        return new CronService(storePath.toString(), job ->
            CronCommand.executeCronJob(agent, null, null, execTool, job)
        );
    }

    public static CronService registerAgentCronTool(AgentLoop agent, Config config) {
        if (agent == null || config == null) {
            return null;
        }

        CronService cronService = createAgentCronService(agent, config);
        agent.registerCronTool(cronService);
        cronService.start();

        return cronService;
    }
}
