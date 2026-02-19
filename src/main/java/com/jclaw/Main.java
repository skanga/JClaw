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
import com.jclaw.version.VersionInfo;

import java.util.Locale;

public class Main {
    public static final String VERSION = VersionInfo.version();

    public static void main(String[] args) {
        if (args.length == 0) {
            printHelp();
            return;
        }

        String command = args[0].toLowerCase(Locale.ROOT);
        try {
            switch (command) {
                case "onboard" -> CommandHandler.onboard();
                case "agent" -> AgentCommand.run(args);
                case "gateway" -> GatewayCommand.run(args);
                case "status" -> StatusCommand.run();
                case "migrate" -> MigrateCommand.run(args);
                case "auth" -> AuthCommand.run(args);
                case "cron" -> CronCommand.run(args);
                case "skills" -> SkillsCommand.run(args);
                case "version", "--version", "-v" -> System.out.println("jclaw " + VERSION);
                default -> {
                    printHelp();
                    System.err.println("Unknown command: " + args[0]);
                }
            }
        } catch (IllegalArgumentException e) {
            System.err.println("Command failed: " + e.getMessage());
        } catch (StartupFailureException e) {
            System.err.println("Command failed: " + e.getMessage());
            if (e.getCause() != null && !(e.getCause() instanceof IllegalArgumentException)) {
                e.getCause().printStackTrace();
            }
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
        System.out.println("  skills     Manage skills (list, install, remove, search, show)");
        System.out.println("  version    Print version");
    }
}
