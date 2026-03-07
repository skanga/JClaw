package com.jclaw.agent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.Clock;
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
    private final Clock clock;
    private final StructuredMemoryStore structuredMemoryStore;

    public MemoryStore(String workspace) {
        this(workspace, Clock.systemDefaultZone());
    }

    public MemoryStore(String workspace, Clock clock) {
        this.memoryDir = Path.of(workspace, "memory");
        this.memoryFile = memoryDir.resolve("MEMORY.md");
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
        this.structuredMemoryStore = new StructuredMemoryStore(workspace);
        try {
            Files.createDirectories(memoryDir);
        } catch (IOException e) {
            log.warn("Failed to create memory directory {}", memoryDir, e);
        }
    }

    public String getMemoryContext() {
        List<String> sections = new ArrayList<>();

        String longTerm = readLongTerm();
        if (!longTerm.isEmpty()) {
            sections.add("## Long-term Memory\n\n" + longTerm);
        }

        String recentNotes = getRecentDailyNotes(3);
        if (!recentNotes.isEmpty()) {
            sections.add("## Recent Daily Notes\n\n" + recentNotes);
        }

        String structuredMemory = structuredMemoryStore.buildContextSection(5);
        if (!structuredMemory.isEmpty()) {
            sections.add(structuredMemory);
        }

        if (sections.isEmpty()) {
            return "";
        }
        return "# Memory\n\n" + String.join("\n\n---\n\n", sections);
    }

    public String readLongTerm() {
        return readIfExists(memoryFile);
    }

    public void writeLongTerm(String content) throws IOException {
        Files.createDirectories(memoryDir);
        Files.writeString(memoryFile, content == null ? "" : content);
    }

    public String readToday() {
        return readIfExists(getTodayFile());
    }

    public void appendToday(String content) throws IOException {
        Path todayFile = getTodayFile();
        Files.createDirectories(todayFile.getParent());

        String existingContent = readIfExists(todayFile);
        String value = content == null ? "" : content;

        String newContent;
        if (existingContent.isEmpty()) {
            String header = "# " + LocalDate.now(clock).format(DateTimeFormatter.ISO_LOCAL_DATE) + "\n\n";
            newContent = header + value;
        } else {
            newContent = existingContent + "\n" + value;
        }

        Files.writeString(todayFile, newContent);
    }

    public String getRecentDailyNotes(int days) {
        if (days <= 0) {
            return "";
        }

        List<String> notes = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            LocalDate date = LocalDate.now(clock).minusDays(i);
            String yyyymmdd = date.format(DAY_FORMAT);
            String yyyymm = yyyymmdd.substring(0, 6);
            Path dayFile = memoryDir.resolve(yyyymm).resolve(yyyymmdd + ".md");
            String note = readIfExists(dayFile);
            if (!note.isEmpty()) {
                notes.add(note);
            }
        }
        return String.join("\n\n---\n\n", notes);
    }

    private Path getTodayFile() {
        String yyyymmdd = LocalDate.now(clock).format(DAY_FORMAT);
        String yyyymm = yyyymmdd.substring(0, 6);
        return memoryDir.resolve(yyyymm).resolve(yyyymmdd + ".md");
    }

    private String readIfExists(Path path) {
        if (!Files.exists(path) || !Files.isRegularFile(path)) {
            return "";
        }
        try {
            return Files.readString(path);
        } catch (IOException e) {
            log.warn("Failed to read memory file {}", path, e);
            return "";
        }
    }

}
