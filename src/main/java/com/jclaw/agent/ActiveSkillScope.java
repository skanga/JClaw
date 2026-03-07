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

    public ActiveSkillScope consume() {
        return new ActiveSkillScope(skillName, capabilities, true);
    }
}
