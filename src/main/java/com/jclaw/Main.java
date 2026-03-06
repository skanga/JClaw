package com.jclaw;

import com.jclaw.cli.AgentCommand;
import com.jclaw.cli.AuthCommand;
import com.jclaw.cli.CommandHandler;
import com.jclaw.cli.CronCommand;
import com.jclaw.cli.GatewayCommand;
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

    public static void main(String[] args) {
        if (args.length == 0) {
            printHelp();
            return;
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
                case "version", "--version", "-v" -> print("jclaw " + VERSION);
                default -> {
                    printHelp();
                    throw new IllegalArgumentException("Unknown command: " + args[0]);
                }
            }
        } catch (IllegalArgumentException e) {
            printErr("Command failed: " + e.getMessage());
        } catch (StartupFailureException e) {
            printErr("Command failed: " + e.getMessage());
            // Startup failures often wrap root causes; log only non-arg validation errors to avoid duplication.
            if (e.getCause() != null && !(e.getCause() instanceof IllegalArgumentException)) {
                log.error("Startup failure", e.getCause());
            }
        } catch (Exception e) {
            printErr("Command failed: " + e.getMessage());
            log.error("Unhandled command failure", e);
        }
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
        print("  version    Print version");
    }

    private static void print(String message) {
        System.out.println(ConsoleOutputSanitizer.sanitize(message));
    }

    private static void printErr(String message) {
        System.err.println(ConsoleOutputSanitizer.sanitize(message));
    }
}
