package com.jclaw.skills;

/**
 * Information about a skill
 */
public record SkillInfo(
    String name,
    String path,
    String source,  // "workspace", "global", or "builtin"
    String description,
    java.util.Set<String> capabilities
) {
    public SkillInfo(String name, String path, String source, String description) {
        this(name, path, source, description, java.util.Set.of());
    }
}
