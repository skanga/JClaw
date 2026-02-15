package com.jclaw.cli;

import com.jclaw.agent.AgentLoop;
import org.jline.reader.LineReader;
import org.jline.reader.LineReaderBuilder;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;

public class InteractiveMode {
    public static void run(AgentLoop agent, String sessionKey) {
        try {
            Terminal terminal = TerminalBuilder.builder().build();
            LineReader reader = LineReaderBuilder.builder()
                .terminal(terminal)
                .build();

            System.out.println("🦞 Interactive mode (Ctrl+C to exit)\n");

            while (true) {
                String input = reader.readLine("🦞 You: ");
                if (input == null || "exit".equalsIgnoreCase(input) || "quit".equalsIgnoreCase(input)) {
                    System.out.println("Goodbye!");
                    break;
                }

                if (input.trim().isEmpty()) {
                    continue;
                }

                String response = agent.processDirect(input, sessionKey);
                System.out.println("\n🦞 " + response + "\n");
            }
        } catch (Exception e) {
            System.err.println("Error in interactive mode: " + e.getMessage());
            e.printStackTrace();
        }
    }
}
