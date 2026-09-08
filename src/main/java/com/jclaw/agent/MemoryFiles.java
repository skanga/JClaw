package com.jclaw.agent;

import com.jclaw.util.JsonMappers;
import java.io.IOException;
import java.nio.file.*;

final class MemoryFiles {
    // Bounded stripes coordinate stores/services for the same workspace without a lifetime map.
    private static final Object[] LOCKS = new Object[64];
    static { for (int i = 0; i < LOCKS.length; i++) LOCKS[i] = new Object(); }
    private MemoryFiles() {}

    static Object lock(Path workspace) {
        Path normalized = workspace.toAbsolutePath().normalize();
        try { normalized = normalized.toRealPath(); } catch (IOException ignored) { }
        return LOCKS[Math.floorMod(normalized.hashCode(), LOCKS.length)];
    }

    static void writeJson(Path path, Object item) throws IOException {
        Files.createDirectories(path.getParent());
        Path temp = Files.createTempFile(path.getParent(), ".memory-", ".tmp");
        try {
            JsonMappers.json().writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), item);
            try { Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }
}
