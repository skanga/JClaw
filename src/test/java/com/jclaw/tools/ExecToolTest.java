// src/test/java/com/jclaw/tools/ExecToolTest.java
package com.jclaw.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import java.nio.file.Path;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ExecToolTest {
    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void testSimpleCommand(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "echo hello"));

        assertTrue(result.isSuccess());
        assertTrue(result.content().contains("hello"));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void testSimpleCommandWindows(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "cmd /c echo hello"));

        assertTrue(result.isSuccess());
        assertTrue(result.content().contains("hello"));
    }

    @Test
    void testDangerousCommandBlocked(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "rm -rf /"));

        assertFalse(result.isSuccess());
        assertTrue(result.content().contains("blocked") || result.content().contains("dangerous"));
    }
}
