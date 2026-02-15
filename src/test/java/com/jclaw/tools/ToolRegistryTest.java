// src/test/java/com/jclaw/tools/ToolRegistryTest.java
package com.jclaw.tools;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.Map;

class ToolRegistryTest {
    @Test
    void testRegisterAndGetTool() {
        ToolRegistry registry = new ToolRegistry();
        Tool mockTool = new Tool() {
            @Override
            public String name() { return "test_tool"; }

            @Override
            public String description() { return "A test tool"; }

            @Override
            public Map<String, Object> parameters() { return Map.of(); }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                return ToolResult.success("test result");
            }
        };

        registry.register(mockTool);
        assertTrue(registry.hasTool("test_tool"));
        assertEquals(mockTool, registry.getTool("test_tool"));
    }

    @Test
    void testToolResultTypes() {
        ToolResult success = ToolResult.success("data");
        assertTrue(success.isSuccess());
        assertEquals("data", success.content());

        ToolResult error = ToolResult.error("error message");
        assertFalse(error.isSuccess());
        assertTrue(error.content().contains("error message"));
    }
}
