package com.jclaw.tools;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class WebSearchToolTest {
    @Test
    void testWebSearchToolCreation() {
        // Mock provider for testing
        SearchProvider mockProvider = (query, count) -> "Mock result for: " + query;

        WebSearchTool tool = new WebSearchTool(mockProvider, 5);
        assertEquals("web_search", tool.name());
        assertTrue(tool.description().contains("Search the web"));
    }

    @Test
    void testWebSearchToolExecution() {
        SearchProvider mockProvider = (query, count) -> "Results for: test query";
        WebSearchTool tool = new WebSearchTool(mockProvider, 5);

        Map<String, Object> args = Map.of("query", "test query");
        ToolResult result = tool.execute(args);

        assertEquals(ToolResult.ResultType.SUCCESS, result.type());
        assertTrue(result.content().contains("Results for: test query"));
    }

    @Test
    void testWebSearchWithCount() {
        SearchProvider mockProvider = (query, count) -> "Results: " + count + " items";
        WebSearchTool tool = new WebSearchTool(mockProvider, 5);

        Map<String, Object> args = Map.of("query", "test", "count", 3);
        ToolResult result = tool.execute(args);

        assertTrue(result.content().contains("3 items"));
    }
}
