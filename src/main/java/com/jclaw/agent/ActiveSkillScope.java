package com.jclaw.agent;

import java.util.Set;

public record ActiveSkillScope(
    String skillName,
    Set<String> capabilities,
    boolean consumed
) {
    public ActiveSkillScope(String skillName, Set<String> capabilities) {
        this(skillName, capabilities, false);
    }

    public ActiveSkillScope {
        capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
    }

    /** Shared transition rules for both main and delegated assistant turns. */
    public static ActiveSkillScope afterTool(ActiveSkillScope current, String tool, com.jclaw.tools.ToolResult result) {
        if ("use_skill".equals(tool)) {
            if (result != null && !result.isError()
                && result.metadata().get("skill") instanceof String name && !name.isBlank()
                && result.metadata().get("capabilities") instanceof java.util.List<?> list) {
                java.util.Set<String> caps = new java.util.LinkedHashSet<>();
                for (Object value : list) if (value instanceof String cap && !cap.isBlank()) caps.add(cap);
                return new ActiveSkillScope(name, caps);
            }
            return current;
        }
        if ("clear_skill".equals(tool)) {
            return result != null && !result.isError() && Boolean.TRUE.equals(result.metadata().get("cleared")) ? null : current;
        }
        return current == null ? null : current.consume();
    }

    public ActiveSkillScope consume() {
        return new ActiveSkillScope(skillName, capabilities, true);
    }
}
