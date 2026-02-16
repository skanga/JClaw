package com.jclaw;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MainTest {
    @Test
    void testMainClassExists() {
        assertNotNull(Main.class);
    }

    @Test
    void testVersionConstantExists() throws Exception {
        var field = Main.class.getDeclaredField("VERSION");
        assertNotNull(field);
        assertEquals(String.class, field.getType());
    }

    @Test
    void testParseAgentCommandOptionsRejectsUnknownFlag() throws Exception {
        var method = Main.class.getDeclaredMethod("parseAgentCommandOptions", String[].class);
        method.setAccessible(true);

        Exception error = assertThrows(Exception.class,
            () -> method.invoke(null, (Object) new String[]{"agent", "--unknown"}));
        assertTrue(error.getCause().getMessage().contains("Unknown option"));
    }

    @Test
    void testParseAgentCommandOptionsRequiresValueForMessage() throws Exception {
        var method = Main.class.getDeclaredMethod("parseAgentCommandOptions", String[].class);
        method.setAccessible(true);

        Exception error = assertThrows(Exception.class,
            () -> method.invoke(null, (Object) new String[]{"agent", "--message"}));
        assertTrue(error.getCause().getMessage().contains("requires a value"));
    }
}
