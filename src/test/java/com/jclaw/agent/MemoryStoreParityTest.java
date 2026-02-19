package com.jclaw.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MemoryStoreParityTest {

    @Test
    void testReadTodayReturnsEmptyWhenDailyNoteMissing(@TempDir Path tempDir) {
        MemoryStore store = new MemoryStore(tempDir.toString());
        assertEquals("", store.readToday());
    }

    @Test
    void testAppendTodayCreatesDailyNoteWithHeader(@TempDir Path tempDir) throws Exception {
        MemoryStore store = new MemoryStore(tempDir.toString());
        store.appendToday("Remember to follow up.");

        String day = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        String month = day.substring(0, 6);
        Path file = tempDir.resolve("memory").resolve(month).resolve(day + ".md");
        assertTrue(Files.exists(file));
        assertEquals("# " + LocalDate.now() + "\n\nRemember to follow up.", Files.readString(file));
    }

    @Test
    void testAppendTodayAppendsContentWithNewline(@TempDir Path tempDir) throws Exception {
        MemoryStore store = new MemoryStore(tempDir.toString());
        store.appendToday("First entry");
        store.appendToday("Second entry");

        String day = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        String month = day.substring(0, 6);
        Path file = tempDir.resolve("memory").resolve(month).resolve(day + ".md");
        assertEquals("# " + LocalDate.now() + "\n\nFirst entry\nSecond entry", Files.readString(file));
    }

    @Test
    void testGetRecentDailyNotesReturnsMostRecentFirst(@TempDir Path tempDir) throws Exception {
        MemoryStore store = new MemoryStore(tempDir.toString());

        LocalDate today = LocalDate.now();
        LocalDate yesterday = today.minusDays(1);

        String todayKey = today.format(DateTimeFormatter.BASIC_ISO_DATE);
        String yesterdayKey = yesterday.format(DateTimeFormatter.BASIC_ISO_DATE);

        Path memoryDir = tempDir.resolve("memory");
        Path todayFile = memoryDir.resolve(todayKey.substring(0, 6)).resolve(todayKey + ".md");
        Path yesterdayFile = memoryDir.resolve(yesterdayKey.substring(0, 6)).resolve(yesterdayKey + ".md");
        Files.createDirectories(todayFile.getParent());
        Files.createDirectories(yesterdayFile.getParent());
        Files.writeString(todayFile, "# " + today + "\nToday note");
        Files.writeString(yesterdayFile, "# " + yesterday + "\nYesterday note");

        String notes = store.getRecentDailyNotes(2);
        assertEquals("# " + today + "\nToday note\n\n---\n\n# " + yesterday + "\nYesterday note", notes);
    }

    @Test
    void testReadAndWriteLongTermMemory(@TempDir Path tempDir) throws Exception {
        MemoryStore store = new MemoryStore(tempDir.toString());
        store.writeLongTerm("Long-term preference: concise responses.");
        assertEquals("Long-term preference: concise responses.", store.readLongTerm());
    }
}
