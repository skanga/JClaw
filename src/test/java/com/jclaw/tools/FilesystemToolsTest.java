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
    void testReadFile(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Path file = workspace.resolve("test.txt");
        Files.writeString(file, "Hello World");

        ReadFileTool tool = new ReadFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of("path", "test.txt"));

        assertTrue(result.isSuccess());
        assertTrue(result.content().contains("Hello World"));
    }

    @Test
    void testReadFileOutsideWorkspaceBlocked(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Path outsideFile = tempDir.resolve("outside.txt");
        Files.writeString(outsideFile, "secret");

        ReadFileTool tool = new ReadFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of("path", "../outside.txt"));

        assertFalse(result.isSuccess());
        assertTrue(result.content().contains("outside working directory"));
    }

    @Test
    void testWriteFile(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);

        WriteFileTool tool = new WriteFileTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of(
            "path", "output.txt",
            "content", "Test content"
        ));

        assertTrue(result.isSuccess());
        assertTrue(Files.exists(workspace.resolve("output.txt")));
        assertEquals("Test content", Files.readString(workspace.resolve("output.txt")));
    }

    @Test
    void testListDir(@TempDir Path tempDir) throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Files.createDirectories(workspace);
        Files.createFile(workspace.resolve("file1.txt"));
        Files.createFile(workspace.resolve("file2.txt"));
        Files.createDirectory(workspace.resolve("subdir"));

        ListDirTool tool = new ListDirTool(workspace.toString(), true);
        ToolResult result = tool.execute(Map.of("path", "."));

        assertTrue(result.isSuccess());
        assertTrue(result.content().contains("file1.txt"));
        assertTrue(result.content().contains("file2.txt"));
        assertTrue(result.content().contains("subdir"));
    }
}
