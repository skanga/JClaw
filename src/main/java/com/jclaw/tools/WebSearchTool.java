package com.jclaw.tools;

import java.util.Map;

public class WebSearchTool implements Tool {
    private final SearchProvider provider;
    private final int maxResults;

    public WebSearchTool(SearchProvider provider, int maxResults) {
        this.provider = provider;
        this.maxResults = maxResults;
    }

    @Override
    public String name() {
        return "web_search";
    }

    @Override
    public String description() {
        return "Search the web for current information. Returns titles, URLs, and snippets from search results.";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "query", Map.of(
                    "type", "string",
                    "description", "Search query"
                ),
                "count", Map.of(
                    "type", "integer",
                    "description", "Number of results (1-10)",
                    "minimum", 1,
                    "maximum", 10
                )
            ),
            "required", new String[]{"query"}
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        Object queryObj = args.get("query");
        if (queryObj == null) {
            return ToolResult.error("query is required");
        }

        String query = queryObj.toString();
        int count = maxResults;

        Object countObj = args.get("count");
        if (countObj != null) {
            try {
                int c = ((Number) countObj).intValue();
                if (c > 0 && c <= 10) {
                    count = c;
                }
            } catch (Exception ignored) {
            }
        }

        try {
            String result = provider.search(query, count);
            // Return user() so users see search results directly (matches Go)
            return ToolResult.user(result);
        } catch (Exception e) {
            return ToolResult.error("search failed: " + e.getMessage());
        }
    }
}
