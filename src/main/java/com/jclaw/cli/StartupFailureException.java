package com.jclaw.cli;

/**
 * Represents failures that occur during startup/initialization paths and should
 * be reported via a single coordinator-driven shutdown flow.
 */
public final class StartupFailureException extends RuntimeException {
    private final String command;
    private final String phase;

    public StartupFailureException(String command, String phase, Throwable cause) {
        super(
            "Startup failed for " + command
                + (phase == null || phase.isBlank() ? "" : " during " + phase)
                + ": " + effectiveCauseMessage(cause),
            cause
        );
        this.command = command == null || command.isBlank() ? "command" : command;
        this.phase = phase == null || phase.isBlank() ? "startup" : phase;
    }

    private static String effectiveCauseMessage(Throwable cause) {
        if (cause == null || cause.getMessage() == null || cause.getMessage().isBlank()) {
            return "unknown error";
        }
        return cause.getMessage();
    }

    public String command() {
        return command;
    }

    public String phase() {
        return phase;
    }
}
