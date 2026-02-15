package com.jclaw.tools;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class WebFetchToolTest {
    @Test
    void testWebFetchToolCreation() {
        WebFetchTool tool = new WebFetchTool(50000);
        assertEquals("web_fetch", tool.name());
        assertTrue(tool.description().contains("Fetch a URL"));
    }

    @Test
    void testWebFetchRequiresUrl() {
        WebFetchTool tool = new WebFetchTool(50000);
        Map<String, Object> args = Map.of();
        ToolResult result = tool.execute(args);

        assertFalse(result.isSuccess());
        assertTrue(result.content().contains("url is required"));
    }

    @Test
    void testWebFetchInvalidUrl() {
        WebFetchTool tool = new WebFetchTool(50000);
        Map<String, Object> args = Map.of("url", "not-a-url");
        ToolResult result = tool.execute(args);

        assertFalse(result.isSuccess());
    }

    @Test
    void testWebFetchRejectsNonHttp() {
        WebFetchTool tool = new WebFetchTool(50000);
        Map<String, Object> args = Map.of("url", "file:///etc/passwd");
        ToolResult result = tool.execute(args);

        assertFalse(result.isSuccess());
        assertTrue(result.content().contains("only http/https"));
    }
}
