// src/test/java/com/jclaw/tools/ExecToolTest.java
package com.jclaw.tools;

import com.jclaw.runtime.ExecutionContext;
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

        assertFalse(result.isError());
        assertTrue(result.forLLM().contains("hello"));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void testSimpleCommandWindows(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "cmd /c echo hello"));

        assertFalse(result.isError());
        assertTrue(result.forLLM().contains("hello"));
    }

    @Test
    void testDangerousCommandBlocked(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "rm -rf /"));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("blocked") || result.forLLM().contains("dangerous"));
    }

    @Test
    void testPathTraversalBlockedWhenRestricted(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "echo ../outside.txt"));

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("blocked"));
    }

    @Test
    void testAbsolutePathOutsideWorkspaceBlockedWhenRestricted(@TempDir Path tempDir) {
        Path outside = tempDir.getParent().resolve("outside.txt").toAbsolutePath().normalize();
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "echo " + outside));

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("blocked"));
    }

    @Test
    void testAbsolutePathOutsideWorkspaceAllowedWhenUnrestricted(@TempDir Path tempDir) {
        Path outside = tempDir.getParent().resolve("outside.txt").toAbsolutePath().normalize();
        ExecTool tool = new ExecTool(tempDir.toString(), false);
        ToolResult result = tool.execute(Map.of("command", "echo " + outside));

        assertFalse(result.isError());
        assertTrue(result.forLLM().contains(outside.toString()));
    }

    @Test
    void testCancellationBeforeExecution(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ExecutionContext context = ExecutionContext.cancellable();
        context.cancel("test cancellation");

        ToolResult result = tool.execute(Map.of("command", "echo hello"), context);

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("cancel"));
    }
}
