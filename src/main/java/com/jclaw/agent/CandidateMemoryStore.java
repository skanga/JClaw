package com.jclaw.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.util.JsonMappers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

public class CandidateMemoryStore {
    private static final ObjectMapper MAPPER = JsonMappers.json();

    private final Path candidatesDir;

    public CandidateMemoryStore(String workspace) {
        this.candidatesDir = Path.of(workspace, "memory", "candidates");
    }

    public void put(CandidateMemoryItem item) throws IOException {
        if (item == null || item.id() == null || item.id().isBlank()) {
            throw new IOException("candidate memory item id is required");
        }
        Files.createDirectories(candidatesDir);
        Path target = candidatesDir.resolve(item.id() + ".json");
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(target.toFile(), item);
    }

    public CandidateMemoryItem findById(String id) throws IOException {
        if (id == null || id.isBlank()) {
            return null;
        }
        Path target = candidatesDir.resolve(id + ".json");
        if (!Files.exists(target)) {
            return null;
        }
        return MAPPER.readValue(target.toFile(), new TypeReference<>() {});
    }

    public void remove(String id) throws IOException {
        if (id == null || id.isBlank()) {
            return;
        }
        Files.deleteIfExists(candidatesDir.resolve(id + ".json"));
    }

    public List<CandidateMemoryItem> list(int limit) throws IOException {
        if (limit <= 0 || !Files.exists(candidatesDir)) {
            return List.of();
        }
        List<CandidateMemoryItem> items = readAll();
        return items.stream()
            .sorted(Comparator.comparing(CandidateMemoryItem::createdAt).reversed())
            .limit(limit)
            .toList();
    }

    public int removeExpired(Instant now) throws IOException {
        if (now == null || !Files.exists(candidatesDir)) {
            return 0;
        }
        int removed = 0;
        for (CandidateMemoryItem item : readAll()) {
            if (isExpired(item, now)) {
                remove(item.id());
                removed++;
            }
        }
        return removed;
    }

    private List<CandidateMemoryItem> readAll() throws IOException {
        if (!Files.exists(candidatesDir)) {
            return List.of();
        }
        List<CandidateMemoryItem> items = new ArrayList<>();
        try (Stream<Path> stream = Files.list(candidatesDir)) {
            for (Path file : stream.filter(path -> path.getFileName().toString().endsWith(".json")).toList()) {
                items.add(MAPPER.readValue(file.toFile(), new TypeReference<>() {}));
            }
        }
        return items;
    }

    private boolean isExpired(CandidateMemoryItem item, Instant now) {
        if (item == null || item.expiresAt() == null || item.expiresAt().isBlank()) {
            return false;
        }
        try {
            return !Instant.parse(item.expiresAt()).isAfter(now);
        } catch (Exception ignored) {
            return false;
        }
    }
}
