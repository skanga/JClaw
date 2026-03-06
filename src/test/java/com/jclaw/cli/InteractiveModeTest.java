package com.jclaw.cli;

import com.jclaw.agent.AgentLoop;
import org.jline.reader.LineReader;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;

class InteractiveModeTest {

    @Test
    void sanitizePromptUsesConsoleOutputSanitizer() {
        String input = "\u201CHello\u201D\u0000";

        String output = InteractiveMode.sanitizePrompt(input);

        assertEquals("\"Hello\"", output);
    }

    @Test
    void sanitizeAssistantSummaryUsesDisplaySanitizer() {
        String input = "\u00E2\u20AC\u0153Hi\u00E2\u20AC\u009D";

        String output = InteractiveMode.sanitizeAssistantSummary(input);

        assertEquals("\"Hi\"", output);
    }

    @Test
    void runWritesSanitizedPromptsAndResponses() {
        AgentLoop agent = Mockito.mock(AgentLoop.class);
        LineReader reader = Mockito.mock(LineReader.class);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        String userInput = "\u201Chello\u201D";
        String rawResponse = "raw response: \u201ctest\u201D \u00E2\u20AC\u0153payload\u00E2\u20AC\u009D \u0000";

        Mockito.when(reader.readLine(Mockito.anyString()))
            .thenReturn(userInput, "exit");
        Mockito.when(agent.processDirect(userInput, "cli:default"))
            .thenReturn(rawResponse);

        InteractiveMode.run(
            agent,
            "cli:default",
            reader,
            new PrintStream(out),
            new PrintStream(err)
        );

        String output = out.toString(StandardCharsets.UTF_8);
        String errors = err.toString(StandardCharsets.UTF_8);

        assertTrue(output.contains("Interactive mode (Ctrl+C to exit)"));
        assertTrue(output.contains("> raw response: \"test\" \"payload\" "));
        assertFalse(output.contains("\u0000"));
        assertFalse(errors.contains("Error in interactive mode"));
        Mockito.verify(agent).processDirect(userInput, "cli:default");
    }

    @Test
    void runExitCommandSkipsAgentProcessCall() {
        AgentLoop agent = Mockito.mock(AgentLoop.class);
        LineReader reader = Mockito.mock(LineReader.class);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        Mockito.when(reader.readLine(Mockito.anyString())).thenReturn("exit");

        InteractiveMode.run(
            agent,
            "cli:default",
            reader,
            new PrintStream(out),
            new PrintStream(err)
        );

        assertFalse(err.toString(StandardCharsets.UTF_8).contains("Error in interactive mode"));
        verifyNoInteractions(agent);
    }
}
