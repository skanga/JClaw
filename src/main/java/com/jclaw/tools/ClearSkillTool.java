package com.jclaw.tools;

import java.util.Map;

public class ClearSkillTool implements Tool {
    @Override
    public String name() {
        return "clear_skill";
    }

    @Override
    public String description() {
        return "Clear the currently active skill scope and return to general tool execution.";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of()
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        return ToolResult.success("Active skill cleared.").withMetadata(Map.of("cleared", true));
    }
}
