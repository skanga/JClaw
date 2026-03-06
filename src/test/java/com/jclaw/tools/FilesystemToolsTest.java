// src/test/java/com/jclaw/tools/FilesystemToolsTest.java
package com.jclaw.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class FilesystemToolsTest {
    @Test
    void readFile(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Path file = workspace.resolve("test.txt");
        Files.writeString(file, "Hello World");

        ReadFileTool tool = new ReadFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of("path", "test.txt"));

        assertTrue(!result.isError());
        assertTrue(result.forLLM().contains("Hello World"));
    }

    @Test
    void readFileOutsideWorkspaceBlocked(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Path outsideFile = tempDir.resolve("outside.txt");
        Files.writeString(outsideFile, "secret");

        ReadFileTool tool = new ReadFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of("path", "../outside.txt"));

        assertFalse(!result.isError());
        assertTrue(result.forLLM().contains("outside working directory"));
    }

    @Test
    void readFileRejectsAbsolutePath(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Path absolute = workspace.resolve("absolute.txt").toAbsolutePath();
        Files.writeString(absolute, "secret");

        ReadFileTool tool = new ReadFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of("path", absolute.toString()));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("absolute paths are not allowed"));
    }

    @Test
    void readFileRejectsNonStringPath(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);

        ReadFileTool tool = new ReadFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of("path", 123));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("path is required and must be a string"));
    }

    @Test
    void writeFile(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);

        WriteFileTool tool = new WriteFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of(
            "path", "output.txt",
            "content", "Test content"
        ));

        assertTrue(!result.isError());
        assertTrue(Files.exists(workspace.resolve("output.txt")));
        assertEquals("Test content", Files.readString(workspace.resolve("output.txt")));
    }

    @Test
    void writeFileRejectsAbsolutePath(@TempDir Path tempDir) {
        Path workspace = tempDir.resolve("workspace");
        assertDoesNotThrow(() -> Files.createDirectories(workspace));

        WriteFileTool tool = new WriteFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of(
            "path", workspace.resolve("absolute.txt").toAbsolutePath().toString(),
            "content", "Test content"
        ));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("absolute paths are not allowed"));
    }

    @Test
    void writeFileRejectsNonStringPath(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);

        WriteFileTool tool = new WriteFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of(
            "path", 123,
            "content", "Test content"
        ));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("path is required and must be a string"));
    }

    @Test
    void writeFileRejectsNonStringContent(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);

        WriteFileTool tool = new WriteFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of(
            "path", "output.txt",
            "content", Map.of("text", "value")
        ));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("content is required and must be a string"));
    }

    @Test
    void listDir(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Files.createFile(workspace.resolve("file1.txt"));
        Files.createFile(workspace.resolve("file2.txt"));
        Files.createDirectory(workspace.resolve("subdir"));

        ListDirTool tool = new ListDirTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of("path", "."));

        assertTrue(!result.isError());
        assertTrue(result.forLLM().contains("file1.txt"));
        assertTrue(result.forLLM().contains("file2.txt"));
        assertTrue(result.forLLM().contains("subdir"));
    }

    @Test
    void listDirRejectsAbsolutePath(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);

        ListDirTool tool = new ListDirTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of("path", workspace.toAbsolutePath().toString()));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("absolute paths are not allowed"));
    }
}
