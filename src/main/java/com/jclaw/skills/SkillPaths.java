package com.jclaw.skills;

import com.jclaw.util.TextUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Skill names are identifiers, never relative or absolute filesystem paths. */
final class SkillPaths {
    private SkillPaths() {}

    static void validateName(String name) {
        if (name == null || !name.matches("[\\p{L}\\p{N}_-][\\p{L}\\p{N}_.-]*")
            || name.endsWith(".") || name.length() > 128
            || name.matches("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\..*)?")) {
            throw new IllegalArgumentException("Invalid skill name: expected one filename component");
        }
    }

    static Path resolve(Path root, String name) throws IOException {
        validateName(name);
        root = root.toAbsolutePath().normalize();
        if (!Files.exists(root)) return root.resolve(name);
        Path expectedRoot = root.getParent().toRealPath().resolve(root.getFileName());
        if (!root.toRealPath().equals(expectedRoot)) throw new IOException("Skill root must not be a symbolic link or junction");
        Path requested = root.resolve(name);
        if (Files.exists(requested, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            && !requested.toRealPath().equals(expectedRoot.resolve(name)))
            throw new IOException("Skill directory must not be a symbolic link or junction");
        Path target = TextUtils.resolvePathInWorkspace(name, root, true);
        if (!target.getParent().equals(root.toRealPath())) throw new IOException("Skill must be a direct child of its root");
        return target;
    }

    static Path file(Path skillDirectory, String relative) {
        return TextUtils.resolvePathInWorkspace(relative, skillDirectory, true);
    }
}
