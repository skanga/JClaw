// src/main/java/com/jclaw/tools/ToolRegistry.java
package com.jclaw.tools;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Collection;

/**
 * Registry for managing available tools
 */
public class ToolRegistry {
    private final Map<String, Tool> tools = new ConcurrentHashMap<>();

    public void register(Tool tool) {
        tools.put(tool.name(), tool);
    }

    public boolean hasTool(String name) {
        return tools.containsKey(name);
    }

    public Tool getTool(String name) {
        return tools.get(name);
    }

    public Collection<Tool> getAllTools() {
        return tools.values();
    }

    public int count() {
        return tools.size();
    }
}
