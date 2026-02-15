package com.jclaw.skills;

/**
 * Information about a skill
 */
public record SkillInfo(
    String name,
    String path,
    String source,  // "workspace", "global", or "builtin"
    String description
) {}
