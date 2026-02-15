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
}
