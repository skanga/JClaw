package com.jclaw.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConsoleOutputSanitizerTest {

    @Test
    void normalizeUnicodePunctuation() {
        String input = "He said \u201Chello\u201D and \u2018goodbye\u2019 to everyone. "
            + "Also mojibake: \u00E2\u20AC\u0153x\u00E2\u20AC\u009Dy\u00E2\u20AC\u02DCz\u00E2\u20AC\u2122.";
        String expected = "He said \"hello\" and 'goodbye' to everyone. "
            + "Also mojibake: \"x\"y'z'.";

        String output = ConsoleOutputSanitizer.sanitize(input);

        assertEquals(expected, output);
    }

    @Test
    void stripControlCharactersButKeepNewlineAndTab() {
        String input = "line1\u0000line2\nline3\tline4\u0007line5\rline6";
        String expected = "line1line2\nline3\tline4line5\rline6";

        String output = ConsoleOutputSanitizer.sanitize(input);

        assertEquals(expected, output);
    }

    @Test
    void sanitizePreservesTabAndNewline() {
        String output = ConsoleOutputSanitizer.sanitize("a\tb\nc\rd");

        assertEquals("a\tb\nc\rd", output);
    }

    @Test
    void stableTruncationForLongResponses() {
        String input = "x".repeat(1200);

        String output = ConsoleOutputSanitizer.sanitize(input, 120);

        assertEquals(120, output.length());
        assertEquals("x".repeat(117), output.substring(0, 117));
        assertEquals("...", output.substring(output.length() - 3));
    }
}
