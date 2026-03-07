package com.jclaw.skills;

import java.util.Set;

/**
 * Validated skill manifest schema.
 */
public record SkillManifest(
    String name,
    String description,
    String version,
    Set<String> capabilities
) {
    public SkillManifest {
        capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
    }
}
