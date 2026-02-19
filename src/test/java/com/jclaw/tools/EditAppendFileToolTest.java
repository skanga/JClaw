package com.jclaw.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EditAppendFileToolTest {

    @Test
    void testEditFileSuccess(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Path file = workspace.resolve("test.txt");
        Files.writeString(file, "Hello World\nThis is a test");

        EditFileTool tool = new EditFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of(
            "path", "test.txt",
            "old_text", "World",
            "new_text", "Universe"
        ));

        assertFalse(result.isError());
        assertTrue(result.silent());
        assertTrue(Files.readString(file).contains("Hello Universe"));
        assertFalse(Files.readString(file).contains("Hello World"));
    }

    @Test
    void testEditFileRequiresUniqueOldText(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Path file = workspace.resolve("test.txt");
        Files.writeString(file, "test test test");

        EditFileTool tool = new EditFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of(
            "path", "test.txt",
            "old_text", "test",
            "new_text", "done"
        ));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("appears"));
    }

    @Test
    void testEditFileBlocksOutsideWorkspace(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Path outside = tempDir.resolve("outside.txt");
        Files.writeString(outside, "secret");

        EditFileTool tool = new EditFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of(
            "path", "../outside.txt",
            "old_text", "secret",
            "new_text", "public"
        ));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("outside working directory"));
    }

    @Test
    void testEditFileRejectsAbsolutePath(@TempDir Path tempDir) {
        Path workspace = tempDir.resolve("workspace");
        assertDoesNotThrow(() -> Files.createDirectories(workspace));

        EditFileTool tool = new EditFileTool(workspace.toString(), true);
        Path absolute = workspace.resolve("forbidden.txt").toAbsolutePath();
        ToolResult result = tool.execute(Map.of(
            "path", absolute.toString(),
            "old_text", "secret",
            "new_text", "public"
        ));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("absolute paths are not allowed"));
    }

    @Test
    void testAppendFileSuccess(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Path file = workspace.resolve("log.txt");
        Files.writeString(file, "line1");

        AppendFileTool tool = new AppendFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of(
            "path", "log.txt",
            "content", "\nline2"
        ));

        assertFalse(result.isError());
        assertTrue(result.silent());
        assertEquals("line1\nline2", Files.readString(file));
    }

    @Test
    void testAppendFileRejectsAbsolutePath(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Path absolute = workspace.resolve("forbidden.txt").toAbsolutePath();

        AppendFileTool tool = new AppendFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of(
            "path", absolute.toString(),
            "content", "data"
        ));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("absolute paths are not allowed"));
    }
}
