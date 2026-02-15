package com.jclaw;

import com.jclaw.agent.AgentLoop;
import com.jclaw.cli.CommandHandler;
import com.jclaw.cli.InteractiveMode;
import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;
import com.jclaw.providers.LLMProvider;
import com.jclaw.providers.ProviderFactory;

public class Main {
    public static final String VERSION = "1.0.0-dev";
    public static final String LOGO = "🦞";

    public static void main(String[] args) {
        if (args.length == 0) {
            printHelp();
            System.exit(1);
        }

        String command = args[0];

        switch (command) {
            case "onboard" -> CommandHandler.onboard();
            case "agent" -> agentCommand(args);
            case "version", "--version", "-v" -> printVersion();
            default -> {
                System.out.println("Unknown command: " + command);
                printHelp();
                System.exit(1);
            }
        }
    }

    private static void agentCommand(String[] args) {
        String message = null;
        String session = "cli:default";

        for (int i = 1; i < args.length; i++) {
            if ("-m".equals(args[i]) || "--message".equals(args[i])) {
                if (i + 1 < args.length) {
                    message = args[++i];
                }
            } else if ("-s".equals(args[i]) || "--session".equals(args[i])) {
                if (i + 1 < args.length) {
                    session = args[++i];
                }
            }
        }

        try {
            Config config = ConfigLoader.load(ConfigLoader.getDefaultConfigPath());
            String workspace = config.workspacePath();
            LLMProvider provider = ProviderFactory.create(config);
            AgentLoop agent = new AgentLoop(workspace, config, provider);

            if (message != null) {
                String response = agent.processDirect(message, session);
                System.out.println("\n" + LOGO + " " + response);
            } else {
                InteractiveMode.run(agent, session);
            }
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static void printHelp() {
        System.out.println(LOGO + " JClaw - Personal AI Assistant v" + VERSION + "\n");
        System.out.println("Usage: jclaw <command>");
        System.out.println();
        System.out.println("Commands:");
        System.out.println("  onboard     Initialize JClaw configuration and workspace");
        System.out.println("  agent       Interact with the agent");
        System.out.println("  version     Show version information");
    }

    private static void printVersion() {
        System.out.println(LOGO + " JClaw " + VERSION);
        System.out.println("  Java: " + System.getProperty("java.version"));
    }
}
