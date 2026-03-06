package com.jclaw.cli;

import com.jclaw.agent.AgentLoop;
import com.jclaw.util.ConsoleOutputSanitizer;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import java.io.PrintStream;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class InteractiveMode {
    private static final Logger log = LoggerFactory.getLogger(InteractiveMode.class);

    static String sanitizePrompt(String prompt) {
        return ConsoleOutputSanitizer.sanitize(prompt);
    }

    static String sanitizeAssistantSummary(String message) {
        return ConsoleOutputSanitizer.sanitizeForAssistantSummary(message);
    }

    public static void run(AgentLoop agent, String sessionKey) {
        run(agent, sessionKey, System.out, System.err);
    }

    static void run(AgentLoop agent, String sessionKey, PrintStream out, PrintStream err) {
        try {
            Terminal terminal = TerminalBuilder.builder().build();
            LineReader reader = LineReaderBuilder.builder()
                .terminal(terminal)
                .build();

            run(agent, sessionKey, reader, out, err);
        } catch (Exception e) {
            err.println(sanitizePrompt("Error in interactive mode: " + e.getMessage()));
            log.error("Error in interactive mode", e);
        }
    }

    static void run(AgentLoop agent, String sessionKey, LineReader reader, PrintStream out, PrintStream err) {
        try {
            out.println(sanitizePrompt("Interactive mode (Ctrl+C to exit)\n"));

            while (true) {
                String input = reader.readLine(sanitizePrompt("You: "));
                if (input == null || "exit".equalsIgnoreCase(input) || "quit".equalsIgnoreCase(input)) {
                    out.println(sanitizePrompt("Goodbye!"));
                    break;
                }

                if (input.trim().isEmpty()) {
                    continue;
                }

                // Keep the REPL simple and synchronous: each user turn waits for a full response
                // before accepting the next line.
                String response = agent.processDirect(input, sessionKey);
                String displayResponse = sanitizeAssistantSummary(response);
                out.println("\n> " + displayResponse + "\n");
            }
        } catch (Exception e) {
            err.println(sanitizePrompt("Error in interactive mode: " + e.getMessage()));
            log.error("Error in interactive mode", e);
        }
    }
}
