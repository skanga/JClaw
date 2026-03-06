// src/test/java/com/jclaw/tools/ExecToolTest.java
package com.jclaw.tools;

import com.jclaw.runtime.ExecutionContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.time.Duration;
import java.nio.file.Path;
import java.util.Map;
import java.util.Locale;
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
    void dangerousCommandBlocked(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "rm -rf /"));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("blocked") || result.forLLM().contains("dangerous"));
    }

    @Test
    void powershellCommandBlocked(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "powershell -Command Get-Date"));

        assertTrue(result.isError());
        assertTrue(
            result.forLLM().toLowerCase(Locale.ROOT).contains("not allowed")
                || result.forLLM().toLowerCase().contains("blocked")
        );
    }

    @Test
    void pathTraversalBlockedWhenRestricted(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", echoCommand("../outside.txt")));

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("blocked"));
    }

    @Test
    void absolutePathOutsideWorkspaceBlockedWhenRestricted(@TempDir Path tempDir) {
        Path outside = tempDir.getParent().resolve("outside.txt").toAbsolutePath().normalize();
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "echo " + outside));

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("blocked"));
    }

    @Test
    void absolutePathOutsideWorkspaceBlockedWhenUnrestricted(@TempDir Path tempDir) {
        Path outside = tempDir.getParent().resolve("outside.txt").toAbsolutePath().normalize();
        ExecTool tool = new ExecTool(tempDir.toString(), false);
        ToolResult result = tool.execute(Map.of("command", echoCommand(outside.toString())));

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("blocked"));
    }

    @Test
    void unsupportedCommandBlockedBySchema() {
        ExecTool tool = new ExecTool("/tmp", true);
        ToolResult result = tool.execute(Map.of("command", "python -c \"print(1)\""));

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("not allowed") || result.forLLM().toLowerCase().contains("blocked"));
    }

    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void testCommandTimeoutHonorsContextDeadline(@TempDir Path tempDir) {
        ExecutionContext context = ExecutionContext.withTimeout(Duration.ofMillis(200));
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "sleep 2"), context);

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("timed out"));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void testUnsupportedCmdSubcommandIsBlocked(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "cmd /c whoami"));

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("unsupported cmd subcommand"));
    }

    @Test
    void cancellationBeforeExecution(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ExecutionContext context = ExecutionContext.cancellable();
        context.cancel("test cancellation");

        ToolResult result = tool.execute(Map.of("command", "echo hello"), context);

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("cancel"));
    }

    @Test
    void commandLengthLimitTriggersError(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        String longArg = "a".repeat(9000);
        ToolResult result = tool.execute(Map.of("command", "echo " + longArg));

        assertTrue(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("too long"));
    }

    @Test
    void workingDirValidationBlocksTraversal(@TempDir Path tempDir) {
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "echo hi", "working_dir", "../etc"));

        assertTrue(result.isError());
        String msg = result.forLLM().toLowerCase();
        assertTrue(msg.contains("outside") || msg.contains("traversal"));
    }

    @Test
    void allowedCmdSubcommandDirWorksOnWindows(@TempDir Path tempDir) {
        if (!isWindows()) {
            return;
        }
        ExecTool tool = new ExecTool(tempDir.toString(), true);
        ToolResult result = tool.execute(Map.of("command", "cmd /c dir"));

        assertFalse(result.isError());
        assertTrue(result.forLLM().toLowerCase().contains("volume") || result.forLLM().toLowerCase().contains("dir"));
    }

    private static String echoCommand(String payload) {
        return isWindows()
            ? "cmd /c echo " + payload
            : "echo " + payload;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
    }
}
