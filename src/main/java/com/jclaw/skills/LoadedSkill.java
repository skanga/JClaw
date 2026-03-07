package com.jclaw.skills;

import java.nio.file.Path;
import java.util.Set;

/**
 * Rich loaded-skill metadata used for runtime capability binding.
 */
public record LoadedSkill(
    String name,
    Path path,
    String source,
    String description,
    Set<String> capabilities,
    String content
) {
    public LoadedSkill {
        capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
        content = content == null ? "" : content;
    }
}
