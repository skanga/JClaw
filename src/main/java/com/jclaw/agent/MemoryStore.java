package com.jclaw.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Persistent memory access for agent context:
 * - memory/MEMORY.md
 * - memory/YYYYMM/YYYYMMDD.md
 */
public class MemoryStore {
    private static final Logger log = LoggerFactory.getLogger(MemoryStore.class);
    private static final DateTimeFormatter DAY_FORMAT = DateTimeFormatter.BASIC_ISO_DATE; // yyyyMMdd

    private final Path memoryDir;
    private final Path memoryFile;

    public MemoryStore(String workspace) {
        this.memoryDir = Path.of(workspace, "memory");
        this.memoryFile = memoryDir.resolve("MEMORY.md");
        try {
            Files.createDirectories(memoryDir);
        } catch (IOException e) {
            log.warn("Failed to create memory directory {}", memoryDir, e);
        }
    }

    public String getMemoryContext() {
        List<String> sections = new ArrayList<>();

        String longTerm = readLongTerm();
        if (!longTerm.isBlank()) {
            sections.add("## Long-term Memory\n\n" + longTerm);
        }

        String recentNotes = getRecentDailyNotes(3);
        if (!recentNotes.isBlank()) {
            sections.add("## Recent Daily Notes\n\n" + recentNotes);
        }

        if (sections.isEmpty()) {
            return "";
        }
        return "# Memory\n\n" + String.join("\n\n---\n\n", sections);
    }

    private String readLongTerm() {
        return readIfExists(memoryFile);
    }

    private String getRecentDailyNotes(int days) {
        List<String> notes = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            LocalDate date = LocalDate.now().minusDays(i);
            String yyyymmdd = date.format(DAY_FORMAT);
            String yyyymm = yyyymmdd.substring(0, 6);
            Path dayFile = memoryDir.resolve(yyyymm).resolve(yyyymmdd + ".md");
            String note = readIfExists(dayFile);
            if (!note.isBlank()) {
                notes.add(note);
            }
        }
        return String.join("\n\n---\n\n", notes);
    }

    private String readIfExists(Path path) {
        if (!Files.exists(path) || !Files.isRegularFile(path)) {
            return "";
        }
        try {
            return Files.readString(path).trim();
        } catch (IOException e) {
            log.warn("Failed to read memory file {}", path, e);
            return "";
        }
    }
}
