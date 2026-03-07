package com.jclaw;

import com.jclaw.cli.AgentCommand;
import com.jclaw.cli.AuditCommand;
import com.jclaw.cli.AuthCommand;
import com.jclaw.cli.CliSecurityFailureException;
import com.jclaw.cli.CommandHandler;
import com.jclaw.cli.CronCommand;
import com.jclaw.cli.GatewayCommand;
import com.jclaw.cli.MemoryCommand;
import com.jclaw.cli.MigrateCommand;
import com.jclaw.cli.StartupFailureException;
import com.jclaw.cli.SkillsCommand;
import com.jclaw.cli.StatusCommand;
import com.jclaw.util.ConsoleOutputSanitizer;
import com.jclaw.version.VersionInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

public class Main {
    private static final Logger log = LoggerFactory.getLogger(Main.class);
    public static final String VERSION = VersionInfo.version();
    static final int EXIT_SUCCESS = 0;
    static final int EXIT_VALIDATION_ERROR = 2;
    static final int EXIT_COMMAND_FAILURE = 3;
    static final int EXIT_SECURITY_FAILURE = 4;
    static final int EXIT_STARTUP_FAILURE = 5;

    public static void main(String[] args) {
        int code = run(args);
        if (shouldExitProcess()) {
            System.exit(code);
        }
    }

    static int run(String[] args) {
        if (args.length == 0) {
            printHelp();
            return EXIT_VALIDATION_ERROR;
        }

        String command = args[0].toLowerCase(Locale.ROOT);
        try {
            // Route to command-specific handlers after normalizing case for CLI usability.
            switch (command) {
                case "onboard" -> CommandHandler.onboard();
                case "agent" -> AgentCommand.run(args);
                case "gateway" -> GatewayCommand.run(args);
                case "status" -> StatusCommand.run();
                case "migrate" -> MigrateCommand.run(args);
                case "auth" -> AuthCommand.run(args);
                case "cron" -> CronCommand.run(args);
                case "skills" -> SkillsCommand.run(args);
                case "audit" -> AuditCommand.run(args);
                case "memory" -> MemoryCommand.run(args);
                case "version", "--version", "-v" -> print("jclaw " + VERSION);
                default -> {
                    printHelp();
                    throw new IllegalArgumentException("Unknown command: " + args[0]);
                }
            }
            return EXIT_SUCCESS;
        } catch (CliSecurityFailureException e) {
            if (!e.alreadyReported()) {
                printErr("Command failed: " + e.getMessage());
            }
            return resolveExitCode(e);
        } catch (IllegalArgumentException e) {
            printErr("Command failed: " + e.getMessage());
            return resolveExitCode(e);
        } catch (StartupFailureException e) {
            printErr("Command failed: " + e.getMessage());
            // Startup failures often wrap root causes; log only non-arg validation errors to avoid duplication.
            if (e.getCause() != null && !(e.getCause() instanceof IllegalArgumentException)) {
                log.error("Startup failure", e.getCause());
            }
            return resolveExitCode(e);
        } catch (Exception e) {
            CliSecurityFailureException securityFailure = CliSecurityFailureException.find(e);
            if (securityFailure == null || !securityFailure.alreadyReported()) {
                printErr("Command failed: " + e.getMessage());
            }
            log.error("Unhandled command failure", e);
            return resolveExitCode(e);
        }
    }

    static int resolveExitCode(Exception error) {
        if (error instanceof StartupFailureException) {
            return EXIT_STARTUP_FAILURE;
        }
        if (error instanceof IllegalArgumentException) {
            return EXIT_VALIDATION_ERROR;
        }
        if (CliSecurityFailureException.isSecurityFailure(error)) {
            return EXIT_SECURITY_FAILURE;
        }
        return EXIT_COMMAND_FAILURE;
    }

    static boolean shouldExitProcess() {
        return !Boolean.getBoolean("jclaw.disable_system_exit");
    }

    private static void printHelp() {
        print("Usage: jclaw <command>");
        print("");
        print("Commands:");
        print("  onboard    Initialize JClaw configuration and workspace");
        print("  agent      Run one-shot or interactive agent");
        print("  gateway    Start gateway + channels + cron + heartbeat");
        print("  status     Show status summary");
        print("  migrate    Copy config/workspace from another home");
        print("  auth       Manage provider auth metadata");
        print("  cron       Manage scheduled jobs");
        print("  skills     Manage skills (list, install, remove, search, show)");
        print("  audit      Verify tool audit logs");
        print("  memory     Inspect or forget staged/durable memory");
        print("  version    Print version");
    }

    private static void print(String message) {
        System.out.println(ConsoleOutputSanitizer.sanitize(message));
    }

    private static void printErr(String message) {
        System.err.println(ConsoleOutputSanitizer.sanitize(message));
    }
}
