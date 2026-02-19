package com.jclaw.cli;

import com.jclaw.config.Config;
import com.jclaw.config.ConfigLoader;

import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;

public final class CliUtils {

    private CliUtils() {}

    public static Config loadConfigRequired() throws IOException {
        return ConfigLoader.load(ConfigLoader.getDefaultConfigPath());
    }

    public static Config loadConfigOrThrow() {
        try {
            return loadConfigRequired();
        } catch (IOException e) {
            throw new RuntimeException("Config missing. Run `jclaw onboard` first.");
        }
    }

    public static Path expandHome(String value) {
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

    public static void enableDebugMode() {
        System.setProperty("org.slf4j.simpleLogger.defaultLogLevel", "debug");

        // Best-effort: if Logback is the active SLF4J backend, promote ROOT to DEBUG.
        try {
            Object loggerFactory = LoggerFactory.getILoggerFactory();
            Class<?> loggerContextClass = Class.forName("ch.qos.logback.classic.LoggerContext");
            if (loggerContextClass.isInstance(loggerFactory)) {
                Object rootLogger = loggerContextClass
                    .getMethod("getLogger", String.class)
                    .invoke(loggerFactory, "ROOT");
                Class<?> levelClass = Class.forName("ch.qos.logback.classic.Level");
                Object debugLevel = levelClass.getField("DEBUG").get(null);
                rootLogger.getClass().getMethod("setLevel", levelClass).invoke(rootLogger, debugLevel);
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // Fallback to backend default behavior.
        }

        System.out.println("Debug mode enabled");
    }

    public static String parseStringArg(String[] args, int optionIndex, String option) {
        if (optionIndex + 1 >= args.length) {
            throw new IllegalArgumentException(option + " requires a value");
        }
        return args[optionIndex + 1];
    }

    public static Integer parsePositiveInt(String[] args, int optionIndex, String option) {
        if (optionIndex + 1 >= args.length) {
            throw new IllegalArgumentException(option + " requires a value");
        }
        try {
            int value = Integer.parseInt(args[optionIndex + 1]);
            if (value <= 0) {
                throw new IllegalArgumentException(option + " must be > 0");
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(option + " must be a valid integer");
        }
    }

    public static Integer parseNonNegativeInt(String[] args, int optionIndex, String option) {
        if (optionIndex + 1 >= args.length) {
            throw new IllegalArgumentException(option + " requires a value");
        }
        try {
            int value = Integer.parseInt(args[optionIndex + 1]);
            if (value < 0) {
                throw new IllegalArgumentException(option + " must be >= 0");
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(option + " must be a valid integer");
        }
    }

    public record AgentCommandOptions(String message, String sessionKey, boolean debug) {}

    public static AgentCommandOptions parseAgentCommandOptions(String[] args) {
        String message = null;
        String sessionKey = "cli:default";
        boolean debug = false;

        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--debug", "-d" -> debug = true;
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

        return new AgentCommandOptions(message, sessionKey, debug);
    }

    public record GatewayCommandOptions(boolean debug) {}

    public static GatewayCommandOptions parseGatewayCommandOptions(String[] args) {
        boolean debug = false;

        for (int i = 1; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--debug", "-d" -> debug = true;
                default -> {
                    if (arg.startsWith("-")) {
                        throw new IllegalArgumentException("Unknown option for gateway: " + arg);
                    }
                    throw new IllegalArgumentException("Unexpected argument for gateway: " + arg);
                }
            }
        }

        return new GatewayCommandOptions(debug);
    }
}
