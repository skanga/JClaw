package com.jclaw;

import com.jclaw.auth.AuthStore;
import com.jclaw.agent.AgentLoop;
import com.jclaw.bus.MessageBus;
import com.jclaw.cli.AuthCommand;
import com.jclaw.cli.CliSecurityFailureException;
import com.jclaw.cli.CliUtils;
import com.jclaw.cli.CronCommand;
import com.jclaw.cli.GatewayCommand;
import com.jclaw.cli.MigrateCommand;
import com.jclaw.cli.SkillsCommand;
import com.jclaw.cli.StartupFailureException;
import com.jclaw.cron.CronJob;
import com.jclaw.skills.SkillInstaller;
import com.jclaw.state.StateManager;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.jclaw.tools.ExecTool;
import com.jclaw.util.AuditLogger;
import com.jclaw.util.TextUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class MainTest {
    @Test
    void mainClassExists() {
        assertNotNull(Main.class);
    }

    @Test
    void versionConstantExists() throws Exception {
        var field = Main.class.getDeclaredField("VERSION");
        assertNotNull(field);
        assertEquals(String.class, field.getType());
    }

    @Test
    void runReturnsSuccessExitCodeForVersionCommand() {
        int code = Main.run(new String[]{"version"});
        assertEquals(0, code);
    }

    @Test
    void runReturnsValidationExitCodeForUnknownCommand() {
        int code = Main.run(new String[]{"does-not-exist"});
        assertEquals(2, code);
    }

    @Test
    void runReturnsValidationExitCodeWhenNoCommandProvided() {
        int code = Main.run(new String[]{});
        assertEquals(2, code);
    }

    @Test
    void resolveExitCodeMapsValidationFailure() {
        assertEquals(2, Main.resolveExitCode(new IllegalArgumentException("bad args")));
    }

    @Test
    void resolveExitCodeMapsStartupFailure() {
        assertEquals(5, Main.resolveExitCode(new StartupFailureException("startup failed", "detail", null)));
    }

    @Test
    void resolveExitCodeMapsGenericCommandFailure() {
        assertEquals(3, Main.resolveExitCode(new RuntimeException("boom")));
    }

    @Test
    void resolveExitCodeMapsSecurityFailure() {
        assertEquals(4, Main.resolveExitCode(new CliSecurityFailureException("blocked")));
    }

    @Test
    void resolveExitCodeMapsWrappedSecurityFailure() {
        assertEquals(4, Main.resolveExitCode(
            new RuntimeException("wrapper", new CliSecurityFailureException("blocked"))
        ));
    }

    @Test
    void shouldExitProcessIsDisabledForTests() {
        String previous = System.getProperty("jclaw.disable_system_exit");
        try {
            System.setProperty("jclaw.disable_system_exit", "true");
            assertFalse(Main.shouldExitProcess());
        } finally {
            if (previous == null) {
                System.clearProperty("jclaw.disable_system_exit");
            } else {
                System.setProperty("jclaw.disable_system_exit", previous);
            }
        }
    }

    @Test
    void reportedSecurityFailureDoesNotPrintGenericTopLevelFailure(@TempDir Path tempDir) throws Exception {
        Path auditPath = tempDir.resolve("audit.jsonl");
        AuditLogger logger = new AuditLogger(auditPath);
        logger.log("session-a", "read_file", "call-1", java.util.Map.of("path", "a.txt"), 10, true, null, "tool_success");
        String tampered = Files.readString(auditPath).replace("\"tool\":\"read_file\"", "\"tool\":\"exec\"");
        Files.writeString(auditPath, tampered);

        String output = captureOutputChecked(() -> Main.main(new String[]{"audit", "verify", auditPath.toString()}));

        assertTrue(output.contains("Audit log verification failed"));
        assertFalse(output.contains("Command failed: Audit log verification failed"));
    }

    @Test
    void parseAgentCommandOptionsRejectsUnknownFlag() {
        Exception error = assertThrows(IllegalArgumentException.class,
            () -> CliUtils.parseAgentCommandOptions(new String[]{"agent", "--unknown"}));
        assertTrue(error.getMessage().contains("Unknown option"));
    }

    @Test
    void parseAgentCommandOptionsRequiresValueForMessage() {
        Exception error = assertThrows(IllegalArgumentException.class,
            () -> CliUtils.parseAgentCommandOptions(new String[]{"agent", "--message"}));
        assertTrue(error.getMessage().contains("requires a value"));
    }

    @Test
    void parseAgentCommandOptionsAcceptsDebugFlag() {
        CliUtils.AgentCommandOptions options = CliUtils.parseAgentCommandOptions(
            new String[]{"agent", "--debug", "--message", "hello"});
        assertTrue(options.debug());
        assertEquals("hello", options.message());
    }

    @Test
    void parseGatewayCommandOptionsAcceptsDebugFlag() {
        CliUtils.GatewayCommandOptions options = CliUtils.parseGatewayCommandOptions(
            new String[]{"gateway", "--debug"});
        assertTrue(options.debug());
    }

    @Test
    void parseGatewayCommandOptionsRejectsUnknownFlag() {
        Exception error = assertThrows(IllegalArgumentException.class,
            () -> CliUtils.parseGatewayCommandOptions(new String[]{"gateway", "--unknown"}));
        assertTrue(error.getMessage().contains("Unknown option"));
    }

    @Test
    void helpIncludesSkillsCommand() {
        String output = captureOutput(() -> Main.main(new String[]{}));
        assertTrue(output.contains("skills     Manage skills"));
    }

    @Test
    void skillsCommandWithoutSubcommandPrintsSkillsHelp() {
        String output = captureOutput(() -> Main.main(new String[]{"skills"}));
        assertTrue(output.contains("skills list"));
        assertTrue(output.contains("skills install <github-repo>"));
        assertFalse(output.contains("Unknown command: skills"));
    }

    @Test
    void skillsCommandHelpFlagPrintsSkillsHelp() {
        String output = captureOutput(() -> Main.main(new String[]{"skills", "--help"}));
        assertTrue(output.contains("skills list"));
        assertTrue(output.contains("skills show <name>"));
    }

    @Test
    void skillsUnknownSubcommandReturnsValidationExitCode(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Path configPath = tempDir.resolve(".jclaw").resolve("config.json");
        Files.createDirectories(configPath.getParent());
        Config defaults = ConfigLoader.createDefault();
        Config.AgentDefaults agentDefaults = defaults.agents().defaults();
        ConfigLoader.save(configPath, defaults.withAgents(new Config.AgentsConfig(
            new Config.AgentDefaults(
                workspace.toString(),
                agentDefaults.restrictToWorkspace(),
                agentDefaults.provider(),
                agentDefaults.model(),
                agentDefaults.maxTokens(),
                agentDefaults.temperature(),
                agentDefaults.maxToolIterations()
            )
        )));

        String previousHome = System.getProperty("user.home");
        System.setProperty("user.home", tempDir.toString());
        int code;
        try {
            code = Main.run(new String[]{"skills", "bogus"});
        } finally {
            if (previousHome == null) {
                System.clearProperty("user.home");
            } else {
                System.setProperty("user.home", previousHome);
            }
        }

        assertEquals(2, code);
    }

    @Test
    void skillsInstallWithoutRepoReturnsValidationExitCode(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Path configPath = tempDir.resolve(".jclaw").resolve("config.json");
        Files.createDirectories(configPath.getParent());
        Config defaults = ConfigLoader.createDefault();
        Config.AgentDefaults agentDefaults = defaults.agents().defaults();
        ConfigLoader.save(configPath, defaults.withAgents(new Config.AgentsConfig(
            new Config.AgentDefaults(
                workspace.toString(),
                agentDefaults.restrictToWorkspace(),
                agentDefaults.provider(),
                agentDefaults.model(),
                agentDefaults.maxTokens(),
                agentDefaults.temperature(),
                agentDefaults.maxToolIterations()
            )
        )));

        String previousHome = System.getProperty("user.home");
        System.setProperty("user.home", tempDir.toString());
        int code;
        try {
            code = Main.run(new String[]{"skills", "install"});
        } finally {
            if (previousHome == null) {
                System.clearProperty("user.home");
            } else {
                System.setProperty("user.home", previousHome);
            }
        }

        assertEquals(2, code);
    }

    @Test
    void authHelpIncludesDeviceCodeOption() {
        String output = captureOutput(() -> Main.main(new String[]{"auth", "--help"}));
        assertTrue(output.contains("--device-code"));
    }

    @Test
    void authStatusShowsNoAuthenticatedProvidersMessage(@TempDir Path tempDir) throws Exception {
        Path authStore = tempDir.resolve("auth.json");
        Path configPath = tempDir.resolve(".jclaw").resolve("config.json");
        Files.createDirectories(configPath.getParent());
        ConfigLoader.save(configPath, ConfigLoader.createDefault());

        String output = runWithIsolatedHome(tempDir, authStore, () ->
            captureOutputChecked(() -> Main.main(new String[]{"auth", "status"}))
        );

        assertTrue(output.contains("No authenticated providers."), () -> "output=\n" + output);
        assertTrue(output.contains("Run: jclaw auth login --provider <name>"), () -> "output=\n" + output);
    }

    @Test
    void authStatusShowsLifecycleDetails(@TempDir Path tempDir) throws Exception {
        Path authStore = tempDir.resolve("auth.json");
        Path configPath = tempDir.resolve(".jclaw").resolve("config.json");
        Files.createDirectories(configPath.getParent());
        ConfigLoader.save(configPath, ConfigLoader.createDefault());

        String output = runWithIsolatedHome(tempDir, authStore, () -> captureOutputChecked(() -> {
            AuthStore.saveCredential(
                "openai",
                new AuthStore.AuthCredential(
                    "openai-token",
                    "oauth",
                    "acct-1",
                    "refresh-1",
                    Instant.now().plusSeconds(3600)
                )
            );
            AuthStore.saveCredential(
                "anthropic",
                new AuthStore.AuthCredential(
                    "anthropic-token",
                    "token",
                    null,
                    null,
                    Instant.now().plusSeconds(60)
                )
            );
            Main.main(new String[]{"auth", "status"});
        }));

        assertTrue(output.contains("Authenticated Providers:"));
        assertTrue(output.contains("openai:"));
        assertTrue(output.contains("anthropic:"));
        assertTrue(output.contains("Method: oauth"));
        assertTrue(output.contains("Method: token"));
        assertTrue(output.contains("Status: active"));
        assertTrue(output.contains("Status: needs refresh"));
        assertTrue(output.contains("Account: acct-1"));
        assertTrue(output.contains("Expires:"));
    }

    @Test
    void runStatusReportsMissingConfig(@TempDir Path tempDir) throws Exception {
        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"status"}))
        );
        assertTrue(output.contains("Config missing:"));
    }

    @Test
    void runStatusPrintsSummary(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Files.writeString(workspace.resolve("HEARTBEAT.md"), "- check status");

        Config config = Config.createDefault()
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    workspace.toString(),
                    true,
                    "openai",
                    "gpt-4o-mini",
                    8192,
                    0.7,
                    20
                )
            ))
            .withChannels(new Config.ChannelsConfig(
                new Config.TelegramConfig(true, "tg-token", null, List.of("u1")),
                null,
                null,
                null
            ))
            .withProviders(new Config.ProvidersConfig(
                new Config.ProviderInfo("anthropic-key", null, null, null),
                new Config.ProviderInfo("openai-key", null, null, null),
                null,
                null,
                null,
                null,
                new Config.ProviderInfo(null, "http://localhost:7000", null, null),
                new Config.ProviderInfo("nvidia-key", "https://integrate.api.nvidia.com/v1", null, null),
                null
            ))
            .withGateway(new Config.GatewayConfig("127.0.0.1", 9001))
            .withHeartbeat(new Config.HeartbeatConfig(true, 15));
        Path configPath = tempDir.resolve(".jclaw").resolve("config.json");
        Files.createDirectories(configPath.getParent());
        ConfigLoader.save(configPath, config);

        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"status"}))
        );

        assertTrue(output.contains("jclaw " + Main.VERSION));
        assertTrue(output.contains("Workspace: " + workspace));
        assertTrue(output.contains("Gateway: 127.0.0.1:9001"));
        assertTrue(output.contains("Default provider: openai"));
        assertTrue(output.contains("Provider auth:"));
        assertTrue(output.contains("  openai: key=set"));
        assertTrue(output.contains("  nvidia: key=set"));
        assertTrue(output.contains("Channels:"));
        assertTrue(output.contains("  telegram: true"));
        assertTrue(output.contains("  discord: false"));
        assertTrue(output.contains("Heartbeat file: " + workspace.resolve("HEARTBEAT.md") + " (present)"));
    }

    @Test
    void resolveWorkspaceFromConfigOrDefault(@TempDir Path tempDir) throws Exception {
        Path home = tempDir;
        Path goodConfig = home.resolve("good.json");
        Path badConfig = home.resolve("bad.json");
        Path defaultWorkspace = home.resolve("fallback");
        Path configuredWorkspace = home.resolve("configured");
        Files.createDirectories(configuredWorkspace);

        ConfigLoader.save(
            goodConfig,
            Config.createDefault()
                .withAgents(new Config.AgentsConfig(
                    new Config.AgentDefaults(
                        configuredWorkspace.toString(),
                        true,
                        "openai",
                        "gpt-4o-mini",
                        8192,
                        0.7,
                        20
                    )
                ))
                .withGateway(new Config.GatewayConfig("127.0.0.1", 8080))
        );

        assertEquals(configuredWorkspace, MigrateCommand.resolveWorkspaceFromConfigOrDefault(home, goodConfig, defaultWorkspace));

        Files.writeString(badConfig, "not-json");
        String output = runWithIsolatedHome(home, null, () -> captureOutputChecked(() -> {
            Path resolved = MigrateCommand.resolveWorkspaceFromConfigOrDefault(home, badConfig, defaultWorkspace);
            assertEquals(defaultWorkspace, resolved);
        }));
        assertTrue(output.contains("Warning: could not parse config"));
    }

    @Test
    void copyPathCopiesFilesAndSkipsMissing(@TempDir Path tempDir) throws Exception {
        Path source = tempDir.resolve("source");
        Path nested = source.resolve("a/b.txt");
        Files.createDirectories(nested.getParent());
        Files.writeString(nested, "payload");

        MigrateCommand.copyPath(source, tempDir.resolve("copied"), false);
        assertEquals("payload", Files.readString(tempDir.resolve("copied/a/b.txt")));

        String output = runWithIsolatedHome(tempDir, null, () -> captureOutputChecked(() ->
            MigrateCommand.copyPath(tempDir.resolve("missing"), tempDir.resolve("target"), false)
        ));
        assertTrue(output.contains("Skip missing path:"));
    }

    @Test
    void runMigrateDryRunCopiesOnly(@TempDir Path tempDir) throws Exception {
        Path source = tempDir.resolve("source-home");
        Path target = tempDir.resolve("target-home");
        Path sourceWorkspace = source.resolve("source-ws");
        Path targetWorkspace = target.resolve("workspace");

        Files.createDirectories(sourceWorkspace);
        Files.writeString(sourceWorkspace.resolve("note.txt"), "hello");

        Path sourceConfig = source.resolve("config.json");
        Files.createDirectories(sourceConfig.getParent());
        ConfigLoader.save(
            sourceConfig,
            Config.createDefault()
                .withAgents(new Config.AgentsConfig(
                    new Config.AgentDefaults(
                        sourceWorkspace.toString(),
                        true,
                        "openai",
                        "gpt-4o-mini",
                        8192,
                        0.7,
                        20
                    )
                ))
                .withGateway(new Config.GatewayConfig("127.0.0.1", 8080))
        );

        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() ->
                MigrateCommand.run(new String[]{
                    "migrate", "--dry-run", "--force", "--source-home", source.toString(), "--target-home", target.toString()
                })
            )
        );

        assertTrue(output.contains("DRY RUN: would copy " + sourceConfig + " -> " + target.resolve("config.json")));
        assertTrue(output.contains("DRY RUN: would copy " + sourceWorkspace + " -> " + targetWorkspace));
        assertTrue(output.contains("Migration dry run complete"));
        assertFalse(Files.exists(target.resolve("config.json")));
        assertFalse(Files.exists(targetWorkspace.resolve("note.txt")));
    }

    @Test
    void runMigrateRejectsConfigAndWorkspaceOnlyTogether() {
        assertThrows(IllegalArgumentException.class, () ->
            MigrateCommand.run(new String[]{"migrate", "--config-only", "--workspace-only", "--source-home", "a", "--target-home", "b"})
        );
    }

    @Test
    void authLoginTokenStoresCredential(@TempDir Path tempDir) throws Exception {
        Path home = tempDir;
        Path configPath = home.resolve(".jclaw").resolve("config.json");
        Files.createDirectories(configPath.getParent());
        ConfigLoader.save(configPath, ConfigLoader.createDefault());
        AuthStore.AuthCredential[] stored = new AuthStore.AuthCredential[1];

        String output = runWithIsolatedHome(home, home.resolve("auth.json"), () ->
            captureOutputChecked(() ->
                Main.main(new String[]{"auth", "login", "--provider", "openai", "--token", "tok-1", "--method", "token"})
            )
        );

        runWithIsolatedHome(home, home.resolve("auth.json"), () ->
            captureOutputChecked(() -> {
                stored[0] = AuthStore.loadCredential("openai");
            })
        );

        assertTrue(output.contains("Set credentials for openai"));
        assertNotNull(stored[0]);
        assertEquals("tok-1", stored[0].accessToken());
    }

    @Test
    void authLoginDeviceCodeIsOpenAiOnly(@TempDir Path tempDir) throws Exception {
        Path home = tempDir;
        Path configPath = home.resolve(".jclaw").resolve("config.json");
        Files.createDirectories(configPath.getParent());
        ConfigLoader.save(configPath, ConfigLoader.createDefault());

        String output = runWithIsolatedHome(home, home.resolve("auth.json"), () ->
            captureOutputChecked(() ->
                Main.main(new String[]{"auth", "login", "--provider", "anthropic", "--device-code"})
            )
        );

        assertTrue(output.contains("--device-code is only supported for provider openai"));
    }

    @Test
    void authLogoutProviderClearsCredential(@TempDir Path tempDir) throws Exception {
        Path home = tempDir;
        Path configPath = home.resolve(".jclaw").resolve("config.json");
        Files.createDirectories(configPath.getParent());
        ConfigLoader.save(configPath, ConfigLoader.createDefault());

        Path authStore = home.resolve("auth.json");
        runWithIsolatedHome(home, authStore, () ->
            captureOutputChecked(() -> AuthStore.saveCredential(
                "openai",
                new AuthStore.AuthCredential("openai-token", "token", null, null, null)
            ))
        );
        final boolean[] hasCredentialAfterLogout = new boolean[1];

        String output = runWithIsolatedHome(home, authStore, () ->
            captureOutputChecked(() -> {
                Main.main(new String[]{"auth", "logout", "--provider", "openai"});
                hasCredentialAfterLogout[0] = AuthStore.hasCredential("openai");
            })
        );

        assertTrue(output.contains("Cleared credentials for openai"));
        assertFalse(hasCredentialAfterLogout[0]);
    }

    @Test
    void skillsUnknownSubcommandPrintsUsage(@TempDir Path tempDir) throws Exception {
        Files.createDirectories(tempDir.resolve(".jclaw"));
        ConfigLoader.save(tempDir.resolve(".jclaw").resolve("config.json"), ConfigLoader.createDefault());

        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"skills", "unknown"}))
        );
        assertTrue(output.contains("Command failed: Unknown skills command: unknown"));
    }

    @Test
    void skillsInstallRequiresRepoArg(@TempDir Path tempDir) throws Exception {
        Files.createDirectories(tempDir.resolve(".jclaw"));
        ConfigLoader.save(tempDir.resolve(".jclaw").resolve("config.json"), ConfigLoader.createDefault());

        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"skills", "install"}))
        );
        assertTrue(output.contains("Command failed: Usage: jclaw skills install <github-repo>"));
    }

    @Test
    void skillsShowMissingSkill(@TempDir Path tempDir) throws Exception {
        Files.createDirectories(tempDir.resolve(".jclaw"));
        ConfigLoader.save(tempDir.resolve(".jclaw").resolve("config.json"), ConfigLoader.createDefault());

        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"skills", "show", "absent"}))
        );
        assertTrue(output.contains("Skill 'absent' not found"));
    }

    @Test
    void cronHelpAndListNoJobs(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        createBaseConfigForCron(tempDir, workspace);

        String helpOutput = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"cron"}))
        );
        assertTrue(helpOutput.contains("cron list"));

        String listOutput = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> {
                Main.main(new String[]{"cron", "list"});
            })
        );
        assertTrue(listOutput.contains("No jobs."));
    }

    @Test
    void cronUnknownSubcommandShowsHelp(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        createBaseConfigForCron(tempDir, workspace);

        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"cron", "unknown"}))
        );
        assertTrue(output.contains("cron list"));
        assertTrue(output.contains("cron add"));
    }

    @Test
    void cronAddListRemoveEnableDisableCycle(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        createBaseConfigForCron(tempDir, workspace);

        String addOutput = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"cron", "add", "--name", "daily", "--message", "check", "--every", "5"}))
        );

        Matcher matcher = Pattern.compile("Added job (.+)").matcher(addOutput);
        assertTrue(matcher.find());
        String jobId = matcher.group(1).trim();

        String disableOutput = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"cron", "disable", jobId}))
        );
        assertTrue(disableOutput.contains("Disabled job " + jobId));

        String enableOutput = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"cron", "enable", jobId}))
        );
        assertTrue(enableOutput.contains("Enabled job " + jobId));

        String listOutput = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"cron", "list"}))
        );
        assertTrue(listOutput.contains(jobId));

        String removeOutput = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"cron", "remove", jobId}))
        );
        assertTrue(removeOutput.contains("Removed job " + jobId));
    }

    @Test
    void cronAddRequiresPayloadOrSchedule(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        createBaseConfigForCron(tempDir, workspace);

        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"cron", "add", "--name", "bad"}))
        );
        assertTrue(output.contains("cron add requires --message or --command"));
    }

    @Test
    void resolveCronPayloadReturnsMessageWhenAvailable() {
        CronJob.CronPayload withMessage = new CronJob.CronPayload("manual", "hello", null, false, null, null);
        CronJob withPayload = new CronJob(
            "1", "job", true, null, withMessage, null, 0L, 0L, false
        );
        CronJob emptyPayload = new CronJob("2", "job", true, null, null, null, 0L, 0L, false);
        CronJob blankMessage = new CronJob(
            "3", "job", true, null,
            new CronJob.CronPayload("manual", "   ", null, false, null, null),
            null, 0L, 0L, false
        );

        assertEquals("hello", CronCommand.resolveCronPayload(withPayload));
        assertNull(CronCommand.resolveCronPayload(emptyPayload));
        assertNull(CronCommand.resolveCronPayload(blankMessage));
    }

    @Test
    void pickDeliveryChannelAndRecipientDefaults() throws Exception {
        StateManager state = new StateManager(System.getProperty("java.io.tmpdir"));
        state.setLastChannel("state-channel");
        state.setLastChatID("state-chat");

        assertEquals("configured", CronCommand.pickDeliveryChannel(state, "configured"));
        assertEquals("state-channel", CronCommand.pickDeliveryChannel(state, ""));

        assertEquals("configured", CronCommand.pickDeliveryTo(state, "configured"));
        assertEquals("state-chat", CronCommand.pickDeliveryTo(state, "   "));

        assertEquals("configured", CronCommand.pickDeliveryChannel(null, "configured"));
        assertNull(CronCommand.pickDeliveryChannel(null, null));
        assertNull(CronCommand.pickDeliveryTo(null, null));
    }

    @Test
    void shouldRecordLastChannel() {
        assertFalse(GatewayCommand.shouldRecordLastChannel(null));
        assertFalse(GatewayCommand.shouldRecordLastChannel(""));
        assertFalse(GatewayCommand.shouldRecordLastChannel("cli"));
        assertFalse(GatewayCommand.shouldRecordLastChannel("system"));
        assertFalse(GatewayCommand.shouldRecordLastChannel("subagent"));
        assertTrue(GatewayCommand.shouldRecordLastChannel("telegram"));
    }

    @Test
    void executeCronJobBranches(@TempDir Path tempDir) throws Exception {
        MessageBus bus = new MessageBus();
        StateManager state = new StateManager(tempDir.toString());
        ExecTool execTool = new ExecTool(tempDir.toString(), false);

        AgentLoop agent = Mockito.mock(AgentLoop.class);
        Mockito.when(agent.processDirect("Hello from cron", "cron:job-1"))
            .thenReturn("agent-processed");

        CronJob.CronPayload messageOnly = new CronJob.CronPayload("manual", "Hello from cron", null, true, "telegram", "chat-123");
        CronJob jobWithMessage = new CronJob(
            "job-1", "message", true, null, messageOnly, null, 0L, 0L, false
        );

        String command = System.getProperty("os.name").toLowerCase().contains("win")
            ? "cmd /c echo command"
            : "echo command";
        CronJob.CronPayload withCommand = new CronJob.CronPayload(
            "manual", null, command, true, "telegram", "chat-456"
        );
        CronJob jobWithCommand = new CronJob(
            "job-2", "command", true, null, withCommand, null, 0L, 0L, false
        );

        CronJob missingPayload = new CronJob("job-3", "missing", true, null, null, null, 0L, 0L, false);
        CronJob missingMessage = new CronJob(
            "job-4", "blank", true, null,
            new CronJob.CronPayload("manual", " ", null, false, null, null),
            null, 0L, 0L, false
        );

        String jobResult = CronCommand.executeCronJob(agent, null, state, execTool, jobWithMessage);
        Object missingPayloadResult = CronCommand.executeCronJob(agent, null, state, execTool, missingPayload);
        Object missingMessageResult = CronCommand.executeCronJob(agent, null, state, execTool, missingMessage);

        assertEquals("Cron job missing payload", missingPayloadResult);
        assertEquals("Cron job missing message", missingMessageResult);
        assertEquals("agent-processed", jobResult);
        Mockito.verify(agent, Mockito.times(1)).processDirect("Hello from cron", "cron:job-1");

        Mockito.when(agent.executeScheduledCommand(jobWithCommand)).thenReturn(com.jclaw.tools.ToolResult.success("command"));
        String commandResult = CronCommand.executeCronJob(agent, bus, null, execTool, jobWithCommand);
        Mockito.verify(agent).executeScheduledCommand(jobWithCommand);
        assertTrue(commandResult.contains("Scheduled command '" + command + "' executed"));

        var outbound = bus.subscribeOutbound(200, TimeUnit.MILLISECONDS);
        assertNotNull(outbound);
        assertEquals("telegram", outbound.channel());
        assertEquals("chat-456", outbound.chatId());
    }

    @Test
    void mainUnknownCommandShowsHelp() {
        String output = captureOutput(() -> Main.main(new String[]{"mystery-command"}));
        assertTrue(output.contains("Unknown command: mystery-command"));
        assertTrue(output.contains("Commands:"));
    }

    @Test
    void mainErrorPathSanitizesMojibakeAndControlCharacters() {
        String output = captureOutput(() ->
            Main.main(new String[]{ "\u00E2\u20AC\u0153bad\u0007cmd\u00E2\u20AC\u009D" })
        );
        assertTrue(output.contains("Unknown command: \"badcmd\""));
        assertFalse(output.contains("\u0007"));
        assertFalse(output.contains("\u0000"));
        assertFalse(output.contains("\u00E2"));
        assertFalse(output.contains("\u20AC"));
        assertFalse(output.contains("\u0153"));
    }

    @Test
    void mainUnknownCommandMessageIsSanitized() {
        String output = captureOutput(() -> Main.main(new String[]{ "\u00E2\u20AC\u0153bad\u00E2\u20AC\u009D" }));
        assertTrue(output.contains("Unknown command: \"bad\""));
        assertFalse(output.contains("\u00E2"));
        assertFalse(output.contains("\u20AC"));
        assertFalse(output.contains("\u0153"));
        assertTrue(output.contains("Commands:"));
    }

    @Test
    void mainAgentWithoutConfigReportsFailure(@TempDir Path tempDir) throws Exception {
        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"agent", "--message", "hello"}))
        );
        assertTrue(output.contains("Command failed: "));
        assertTrue(output.contains("Config missing"));
    }

    @Test
    void mainGatewayWithoutConfigReportsFailure(@TempDir Path tempDir) throws Exception {
        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"gateway", "--debug"}))
        );
        assertTrue(output.contains("Command failed: "));
        assertTrue(output.contains("Config missing"));
    }

    @Test
    void enableDebugModeSetsLoggerProperties() {
        String output = captureOutput(CliUtils::enableDebugMode);
        assertEquals("debug", System.getProperty("org.slf4j.simpleLogger.defaultLogLevel"));
        assertTrue(output.contains("Debug mode enabled"));
    }

    @Test
    void mainAuthUnknownSubcommandShowsHelp() {
        String output = captureOutput(() -> Main.main(new String[]{"auth", "dance"}));
        assertTrue(output.contains("auth status"));
        assertTrue(output.contains("auth login --provider <name>"));
    }

    @Test
    void mainVersionAliases() {
        String version = Main.VERSION;
        assertTrue(captureOutput(() -> Main.main(new String[]{"version"})).contains("jclaw " + version));
        assertTrue(captureOutput(() -> Main.main(new String[]{"--version"})).contains("jclaw " + version));
        assertTrue(captureOutput(() -> Main.main(new String[]{"-v"})).contains("jclaw " + version));
    }

    @Test
    void hasTextUtility() {
        assertFalse(TextUtils.hasText(null));
        assertFalse(TextUtils.hasText(""));
        assertFalse(TextUtils.hasText("  "));
        assertTrue(TextUtils.hasText("value"));
    }

    @Test
    void expandHomeAndNullHandling() {
        Path home = Path.of(System.getProperty("user.home"));
        assertEquals(home, CliUtils.expandHome(null));
        assertEquals(home, CliUtils.expandHome("~"));
        assertEquals(home.resolve("workspace"), CliUtils.expandHome("~/workspace"));
        assertEquals(home.resolve("workspace"), CliUtils.expandHome("~\\workspace"));
        assertEquals(Path.of("relative"), CliUtils.expandHome("relative"));
    }

    @Test
    void printMigrateHelp() {
        String output = captureOutput(MigrateCommand::printHelp);
        assertTrue(output.contains("Usage: jclaw migrate [options]"));
        assertTrue(output.contains("--dry-run"));
        assertTrue(output.contains("--source-home <path>"));
        assertTrue(output.contains("--target-home <path>"));
    }

    @Test
    void runMigrateHelp() throws Exception {
        String output = runWithIsolatedHome(Path.of("."), null, () ->
            captureOutputChecked(() -> MigrateCommand.run(new String[]{"migrate", "--help"}))
        );
        assertTrue(output.contains("Usage: jclaw migrate [options]"));
    }

    @Test
    void runMigrateConfigOnlyCopiesConfigOnly(@TempDir Path tempDir) throws Exception {
        Path source = tempDir.resolve("source");
        Path target = tempDir.resolve("target");
        Path sourceWorkspace = source.resolve("source-workspace");
        Path sourceConfig = source.resolve("config.json");

        Files.createDirectories(sourceWorkspace);
        Files.writeString(sourceWorkspace.resolve("note.txt"), "config-only");

        Config config = Config.createDefault()
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    sourceWorkspace.toString(),
                    true,
                    "openai",
                    "gpt-4o-mini",
                    8192,
                    0.7,
                    10
                )
            ))
            .withGateway(new Config.GatewayConfig("127.0.0.1", 8080))
            .withHeartbeat(new Config.HeartbeatConfig(false, 0));
        ConfigLoader.save(sourceConfig, config);

        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> MigrateCommand.run(new String[]{
                "migrate", "--force", "--config-only",
                "--source-home", source.toString(),
                "--target-home", target.toString()
            }))
        );

        assertTrue(output.contains("Migration complete"));
        assertTrue(Files.exists(target.resolve("config.json")));
        assertFalse(Files.exists(target.resolve("source-workspace")));
    }

    @Test
    void runMigrateWorkspaceOnlyCopiesWorkspaceOnly(@TempDir Path tempDir) throws Exception {
        Path source = tempDir.resolve("source");
        Path target = tempDir.resolve("target");
        Path sourceWorkspace = source.resolve("source-workspace");
        Path sourceConfig = source.resolve("config.json");

        Files.createDirectories(sourceWorkspace);
        Files.writeString(sourceWorkspace.resolve("note.txt"), "workspace-only");

        Config config = Config.createDefault()
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    sourceWorkspace.toString(),
                    true,
                    "openai",
                    "gpt-4o-mini",
                    8192,
                    0.7,
                    10
                )
            ))
            .withGateway(new Config.GatewayConfig("127.0.0.0", 8080))
            .withHeartbeat(new Config.HeartbeatConfig(false, 0));
        ConfigLoader.save(sourceConfig, config);

        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> MigrateCommand.run(new String[]{
                "migrate", "--force", "--workspace-only",
                "--source-home", source.toString(),
                "--target-home", target.toString()
            }))
        );

        assertTrue(output.contains("Migration complete"));
        assertFalse(Files.exists(target.resolve("config.json")));
        assertTrue(Files.exists(target.resolve("source-workspace").resolve("note.txt")));
    }

    @Test
    void runMigrateAbortsWithoutForce(@TempDir Path tempDir) throws Exception {
        Path source = tempDir.resolve("source");
        Path target = tempDir.resolve("target");
        Path sourceWorkspace = source.resolve("workspace");
        Path sourceConfig = source.resolve("config.json");

        Files.createDirectories(sourceWorkspace);
        Files.writeString(sourceWorkspace.resolve("note.txt"), "abort");

        Config config = Config.createDefault()
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    sourceWorkspace.toString(),
                    true,
                    "openai",
                    "gpt-4o-mini",
                    8192,
                    0.7,
                    10
                )
            ))
            .withGateway(new Config.GatewayConfig("127.0.0.0", 8080))
            .withHeartbeat(new Config.HeartbeatConfig(false, 0));
        ConfigLoader.save(sourceConfig, config);

        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputWithInput("n\n", () -> MigrateCommand.run(
                new String[]{"migrate", "--source-home", source.toString(), "--target-home", target.toString()}
            ))
        );

        assertTrue(output.contains("Proceed? (y/n):"));
        assertTrue(output.contains("Aborted."));
        assertFalse(Files.exists(target.resolve("config.json")));
        assertFalse(Files.exists(target.resolve("workspace")));
    }

    @Test
    void resolveBuiltinSkillsDirectoryUsesCandidate(@TempDir Path tempDir) {
        Path globalDir = tempDir.resolve(".jclaw");
        Path candidate = globalDir.resolve("jclaw").resolve("skills");
        try { Files.createDirectories(candidate.resolve("weather")); } catch (IOException e) { fail(e); }

        Path result = SkillsCommand.resolveBuiltinSkillsDirectory(globalDir);
        assertEquals(candidate.toAbsolutePath().normalize(), result);

        Path fallbackGlobal = tempDir.resolve("fallback-jclaw");
        Path fallback = SkillsCommand.resolveBuiltinSkillsDirectory(fallbackGlobal);
        assertEquals(
            fallbackGlobal.resolve("jclaw").resolve("skills").toAbsolutePath().normalize(),
            fallback
        );
    }

    @Test
    void setProviderCredentialsCoversAllProviders() {
        Config base = ConfigLoader.createDefault();

        String[] providerNames = {"anthropic", "openai", "openrouter", "groq", "zhipu", "gemini", "vllm", "nvidia"};
        for (String providerName : providerNames) {
            Config updated = AuthCommand.setProviderCredentials(
                base,
                providerName,
                providerName + "-token",
                providerName + "-method"
            );
            Config.ProviderInfo provider = switch (providerName) {
                case "anthropic" -> updated.providers().anthropic();
                case "openai" -> updated.providers().openai();
                case "openrouter" -> updated.providers().openrouter();
                case "groq" -> updated.providers().groq();
                case "zhipu" -> updated.providers().zhipu();
                case "gemini" -> updated.providers().gemini();
                case "vllm" -> updated.providers().vllm();
                case "nvidia" -> updated.providers().nvidia();
                default -> null;
            };
            assertNotNull(provider);
            assertEquals(providerName + "-token", provider.apiKey());
            assertEquals(providerName + "-method", provider.authMethod());
        }
    }

    @Test
    void setProviderCredentialsRejectsUnsupportedProvider() {
        assertThrows(
            IllegalArgumentException.class,
            () -> AuthCommand.setProviderCredentials(ConfigLoader.createDefault(), "deepseek", "token", "method")
        );
    }

    @Test
    void clearAllProviderCredentialsPreservesMetadata() {
        Config.ProvidersConfig providers = new Config.ProvidersConfig(
            new Config.ProviderInfo("anthropic-key", "https://anthropic", "a-proxy", "auth", "connect", false),
            new Config.ProviderInfo("openai-key", "https://openai", "o-proxy", "auth", "connect", false),
            new Config.ProviderInfo("openrouter-key", "https://openrouter", "or-proxy", "auth", "connect", false),
            new Config.ProviderInfo("groq-key", "https://groq", "g-proxy", "auth", "connect", false),
            new Config.ProviderInfo("zhipu-key", "https://zhipu", "z-proxy", "auth", "connect", false),
            new Config.ProviderInfo("gemini-key", "https://gemini", "gm-proxy", "auth", "connect", false),
            new Config.ProviderInfo("vllm-key", "https://vllm", "v-proxy", "auth", "connect", false),
            new Config.ProviderInfo("nvidia-key", "https://nvidia", "n-proxy", "auth", "connect", false),
            null
        );
        Config base = ConfigLoader.createDefault()
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    "workspace",
                    true,
                    "openai",
                    "gpt-4o-mini",
                    8192,
                    0.7,
                    10
                )
            ))
            .withProviders(providers)
            .withGateway(new Config.GatewayConfig("127.0.0.1", 8080));

        Config cleared = AuthCommand.clearAllProviderCredentials(base);
        assertNotNull(cleared.providers().anthropic());
        assertNull(cleared.providers().anthropic().apiKey());
        assertEquals("https://anthropic", cleared.providers().anthropic().apiBase());
        assertEquals("a-proxy", cleared.providers().anthropic().proxy());
        assertNull(cleared.providers().anthropic().authMethod());

        assertNotNull(cleared.providers().openai());
        assertNull(cleared.providers().openai().apiKey());
        assertEquals("https://openai", cleared.providers().openai().apiBase());
        assertEquals("o-proxy", cleared.providers().openai().proxy());
        assertNull(cleared.providers().openai().authMethod());
    }

    @Test
    void authLoginAnthropicReadsTokenFromStdin(@TempDir Path tempDir) throws Exception {
        Path home = tempDir;
        Path configPath = home.resolve(".jclaw").resolve("config.json");
        Files.createDirectories(configPath.getParent());
        ConfigLoader.save(configPath, ConfigLoader.createDefault());

        Path authStore = home.resolve("auth.json");
        AuthStore.AuthCredential[] stored = new AuthStore.AuthCredential[1];
        String output = runWithIsolatedHome(home, authStore, () ->
            captureOutputWithInput("anthropic-token\n", () ->
                Main.main(new String[]{"auth", "login", "--provider", "anthropic"})
            )
        );

        assertTrue(output.contains("Token for anthropic"));
        runWithIsolatedHome(home, authStore, () ->
            captureOutputChecked(() -> {
                stored[0] = AuthStore.loadCredential("anthropic");
            })
        );
        assertNotNull(stored[0]);
        assertEquals("anthropic-token", stored[0].accessToken());
    }

    @Test
    void authLogoutAllClearsCredentials(@TempDir Path tempDir) throws Exception {
        Path home = tempDir;
        Path configPath = home.resolve(".jclaw").resolve("config.json");
        Files.createDirectories(configPath.getParent());
        Config base = ConfigLoader.createDefault()
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    home.resolve("workspace").toString(),
                    true,
                    "openai",
                    "gpt-4o-mini",
                    8192,
                    0.7,
                    10
                )
            ))
            .withProviders(new Config.ProvidersConfig(
                new Config.ProviderInfo("anthropic-key", null, null, "token", null, false),
                new Config.ProviderInfo("openai-key", null, null, "token", null, false),
                null,
                null,
                null,
                null,
                null,
                null,
                null
            ))
            .withGateway(new Config.GatewayConfig("127.0.0.1", 8080))
            .withHeartbeat(new Config.HeartbeatConfig(false, 0));
        ConfigLoader.save(configPath, base);
        Path authStore = home.resolve("auth.json");

        runWithIsolatedHome(home, authStore, () ->
            captureOutputChecked(() -> {
                AuthStore.saveCredential("openai", new AuthStore.AuthCredential("openai-token", "token", null, null, null));
                AuthStore.saveCredential("anthropic", new AuthStore.AuthCredential("anthropic-token", "token", null, null, null));
            })
        );
        final boolean[] hasOpenai = new boolean[1];
        final boolean[] hasAnthropic = new boolean[1];

        String output = runWithIsolatedHome(home, authStore, () ->
            captureOutputChecked(() -> Main.main(new String[]{"auth", "logout"}))
        );
        assertTrue(output.contains("Cleared credentials for all providers"));
        runWithIsolatedHome(home, authStore, () ->
            captureOutputChecked(() -> {
                hasOpenai[0] = AuthStore.hasCredential("openai");
                hasAnthropic[0] = AuthStore.hasCredential("anthropic");
            })
        );
        assertFalse(hasOpenai[0]);
        assertFalse(hasAnthropic[0]);
    }

    @Test
    void skillsListShowsInstalledSkills(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Path skillPath = workspace.resolve("skills").resolve("weather");
        Files.createDirectories(skillPath);
        Files.writeString(skillPath.resolve("SKILL.md"), "---\ndescription: \"Weather lookup\"\n---\n# Weather\n");

        Path configPath = tempDir.resolve(".jclaw").resolve("config.json");
        Files.createDirectories(configPath.getParent());
        ConfigLoader.save(
            configPath,
            Config.createDefault()
                .withAgents(new Config.AgentsConfig(
                    new Config.AgentDefaults(
                        workspace.toString(),
                        true,
                        "openai",
                        "gpt-4o-mini",
                        8192,
                        0.7,
                        20
                    )
                ))
                .withGateway(new Config.GatewayConfig("127.0.0.1", 8080))
                .withHeartbeat(new Config.HeartbeatConfig(false, 0))
        );

        String output = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"skills", "list"}))
        );
        assertTrue(output.contains("Installed Skills:"));
        assertTrue(output.contains("  weather (workspace)"));
        assertTrue(output.contains("Weather lookup"));
    }

    @Test
    void skillsListBuiltinAndInstallBuiltinFromLocalDirectory(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Path builtin = tempDir.resolve(".jclaw").resolve("jclaw").resolve("skills").resolve("weather");
        Files.createDirectories(builtin);
        Files.writeString(
            builtin.resolve("manifest.json"),
            """
            {
              "name": "weather",
              "description": "Weather tool",
              "version": "1.0.0",
              "capabilities": ["read"]
            }
            """
        );
        Files.writeString(
            builtin.resolve("SKILL.md"),
            "---\ndescription: \"Weather tool\"\n---\n# Weather\n"
        );

        Path configPath = tempDir.resolve(".jclaw").resolve("config.json");
        Files.createDirectories(configPath.getParent());
        ConfigLoader.save(
            configPath,
            Config.createDefault()
                .withAgents(new Config.AgentsConfig(
                    new Config.AgentDefaults(
                        workspace.toString(),
                        true,
                        "openai",
                        "gpt-4o-mini",
                        8192,
                        0.7,
                        20
                    )
                ))
                .withGateway(new Config.GatewayConfig("127.0.0.1", 8080))
                .withHeartbeat(new Config.HeartbeatConfig(false, 0))
        );

        String listBuiltinOutput = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"skills", "list-builtin"}))
        );
        assertTrue(listBuiltinOutput.contains("Available Builtin Skills:"));
        assertTrue(listBuiltinOutput.contains("  weather"));

        String installBuiltinOutput = runWithIsolatedHome(tempDir, null, () ->
            captureOutputChecked(() -> Main.main(new String[]{"skills", "install-builtin"}))
        );
        assertTrue(installBuiltinOutput.contains("Installed builtin skills:"));
        assertTrue(installBuiltinOutput.contains("  weather"));
        assertTrue(Files.exists(workspace.resolve("skills").resolve("weather").resolve("SKILL.md")));
    }

    @Test
    void skillsInstallAndRemoveCommandsInvokeInstaller() throws IOException, InterruptedException {
        SkillInstaller installer = Mockito.mock(SkillInstaller.class);

        String installOutput = captureOutput(() -> SkillsCommand.installCmd(installer, "owner/weather"));
        Mockito.verify(installer).installFromGitHub("owner/weather");
        assertTrue(installOutput.contains("Installing skill from owner/weather"));

        String removeOutput = captureOutput(() -> SkillsCommand.removeCmd(installer, "weather"));
        Mockito.verify(installer).uninstall("weather");
        assertTrue(removeOutput.contains("Removing skill 'weather'"));
    }

    @Test
    void skillsInstallCommandReportsError() throws IOException, InterruptedException {
        SkillInstaller installer = Mockito.mock(SkillInstaller.class);
        Mockito.doThrow(new RuntimeException("boom")).when(installer).installFromGitHub("owner/weather");

        Exception error = assertThrows(
            RuntimeException.class,
            () -> SkillsCommand.installCmd(installer, "owner/weather")
        );
        assertTrue(error.getMessage().contains("Failed to install skill"));
    }

    @Test
    void skillsListBuiltinAndSearchCommands() throws IOException, InterruptedException {
        SkillInstaller installer = Mockito.mock(SkillInstaller.class);

        Mockito.when(installer.listBuiltinSkills()).thenReturn(List.of());
        String listBuiltinEmpty = captureOutput(() -> SkillsCommand.listBuiltinCmd(installer));
        assertTrue(listBuiltinEmpty.contains("No builtin skills available."));

        Mockito.when(installer.listBuiltinSkills()).thenReturn(List.of(
            new SkillInstaller.BuiltinSkill(
                "weather",
                "/tmp/weather",
                true,
                "Weather skill description"
            )
        ));
        String listBuiltin = captureOutput(() -> SkillsCommand.listBuiltinCmd(installer));
        assertTrue(listBuiltin.contains("Available Builtin Skills:"));
        assertTrue(listBuiltin.contains("weather"));
        assertTrue(listBuiltin.contains("Weather skill description"));

        Mockito.when(installer.listAvailableSkills()).thenReturn(List.of(
            new SkillInstaller.AvailableSkill(
                "weather",
                "https://github.com/example/weather",
                "Weather forecast tool",
                "weather-team",
                List.of("cli", "ai")
            )
        ));
        String searchOutput = captureOutput(() -> SkillsCommand.searchCmd(installer));
        assertTrue(searchOutput.contains("Available Skills (1):"));
        assertTrue(searchOutput.contains("weather"));
        assertTrue(searchOutput.contains("Repo: https://github.com/example/weather"));
        assertTrue(searchOutput.contains("Author: weather-team"));
        assertTrue(searchOutput.contains("Tags: [cli, ai]"));
    }

    private static String captureOutput(Runnable runnable) {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try {
            PrintStream capture = new PrintStream(output, true, StandardCharsets.UTF_8);
            System.setOut(capture);
            System.setErr(capture);
            runnable.run();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
        return output.toString(StandardCharsets.UTF_8);
    }

    private static String captureOutputChecked(CheckedRunnable runnable) throws Exception {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try {
            PrintStream capture = new PrintStream(output, true, StandardCharsets.UTF_8);
            System.setOut(capture);
            System.setErr(capture);
            runnable.run();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
        return output.toString(StandardCharsets.UTF_8);
    }

    private static String captureOutputWithInput(String input, CheckedRunnable runnable) throws Exception {
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        InputStream originalIn = System.in;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try {
            PrintStream capture = new PrintStream(output, true, StandardCharsets.UTF_8);
            System.setOut(capture);
            System.setErr(capture);
            System.setIn(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)));
            runnable.run();
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
            System.setIn(originalIn);
        }
        return output.toString(StandardCharsets.UTF_8);
    }

    private static String runWithIsolatedHome(Path home, Path authStore, CheckedSupplier<String> runnable) throws Exception {
        String previousHome = System.getProperty("user.home");
        String previousStore = System.getProperty("jclaw.auth.store");
        try {
            System.setProperty("user.home", home.toString());
            if (authStore != null) {
                System.setProperty("jclaw.auth.store", authStore.toString());
            } else {
                System.clearProperty("jclaw.auth.store");
            }
            return runnable.get();
        } finally {
            if (previousHome == null) {
                System.clearProperty("user.home");
            } else {
                System.setProperty("user.home", previousHome);
            }
            if (previousStore == null) {
                System.clearProperty("jclaw.auth.store");
            } else {
                System.setProperty("jclaw.auth.store", previousStore);
            }
        }
    }

    private static void createBaseConfigForCron(Path home, Path workspace) throws Exception {
        Path configPath = home.resolve(".jclaw").resolve("config.json");
        Files.createDirectories(configPath.getParent());
        Config config = ConfigLoader.createDefault()
            .withAgents(new Config.AgentsConfig(
                new Config.AgentDefaults(
                    workspace.toString(),
                    true,
                    "openai",
                    "gpt-4o-mini",
                    8192,
                    0.7,
                    10
                )
            ))
            .withGateway(new Config.GatewayConfig("127.0.0.1", 8080))
            .withHeartbeat(new Config.HeartbeatConfig(true, 30));
        ConfigLoader.save(configPath, config);
    }

    @FunctionalInterface
    private interface CheckedSupplier<T> {
        T get() throws Exception;
    }

    @FunctionalInterface
    private interface CheckedRunnable {
        void run() throws Exception;
    }
}
