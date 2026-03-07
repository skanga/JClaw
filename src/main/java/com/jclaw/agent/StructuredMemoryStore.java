package com.jclaw.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.util.JsonMappers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

public class StructuredMemoryStore {
    private static final ObjectMapper MAPPER = JsonMappers.json();

    private final Path workspacePath;
    private final Path itemsDir;
    private final Path categoriesDir;

    public StructuredMemoryStore(String workspace) {
        this.workspacePath = Path.of(workspace).toAbsolutePath().normalize();
        Path memoryDir = Path.of(workspace, "memory");
        this.itemsDir = memoryDir.resolve("items");
        this.categoriesDir = memoryDir.resolve("categories");
    }

    public String workspacePath() {
        return workspacePath.toString();
    }

    public void put(StructuredMemoryItem item) throws IOException {
        if (item == null || item.id() == null || item.id().isBlank()) {
            throw new IOException("structured memory item id is required");
        }
        Files.createDirectories(itemsDir);
        Files.createDirectories(categoriesDir);
        Path target = itemsDir.resolve(item.id() + ".json");
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(target.toFile(), item);
        rewriteCategorySummary(item.category());
    }

    public List<StructuredMemoryItem> topItems(int limit) throws IOException {
        if (limit <= 0 || !Files.exists(itemsDir)) {
            return List.of();
        }
        List<StructuredMemoryItem> items = readAll();
        return items.stream()
            .sorted(Comparator.comparingDouble(StructuredMemoryItem::salience).reversed())
            .limit(limit)
            .toList();
    }

    public String categorySummary(String category) throws IOException {
        if (category == null || category.isBlank()) {
            return "";
        }
        Path file = categoriesDir.resolve(safeCategory(category) + ".md");
        if (!Files.exists(file)) {
            return "";
        }
        return Files.readString(file);
    }

    public String buildContextSection(int limit) {
        try {
            List<StructuredMemoryItem> items = topItems(limit);
            if (items.isEmpty()) {
                return "";
            }
            StringBuilder sb = new StringBuilder("## Structured Memory\n\n");
            for (StructuredMemoryItem item : items) {
                sb.append("- [")
                    .append(item.category())
                    .append("] ")
                    .append(item.content());
                if (!item.tags().isEmpty()) {
                    sb.append(" (tags: ").append(String.join(", ", item.tags())).append(")");
                }
                sb.append('\n');
            }
            return sb.toString().trim();
        } catch (IOException e) {
            return "";
        }
    }

    public StructuredMemoryItem findById(String id) throws IOException {
        if (id == null || id.isBlank()) {
            return null;
        }
        Path target = itemsDir.resolve(id + ".json");
        if (!Files.exists(target)) {
            return null;
        }
        return MAPPER.readValue(target.toFile(), new TypeReference<>() {});
    }

    public List<StructuredMemoryItem> itemsByCategory(String category) throws IOException {
        if (category == null || category.isBlank()) {
            return List.of();
        }
        return readAll().stream()
            .filter(item -> category.equalsIgnoreCase(item.category()))
            .sorted(Comparator.comparingDouble(StructuredMemoryItem::salience).reversed())
            .toList();
    }

    public void remove(String id) throws IOException {
        StructuredMemoryItem existing = findById(id);
        if (existing == null) {
            return;
        }
        Files.deleteIfExists(itemsDir.resolve(id + ".json"));
        rewriteCategorySummary(existing.category());
    }

    private void rewriteCategorySummary(String category) throws IOException {
        if (category == null || category.isBlank()) {
            return;
        }
        List<StructuredMemoryItem> categoryItems = itemsByCategory(category);
        StringBuilder sb = new StringBuilder("# ").append(category).append("\n\n");
        for (StructuredMemoryItem item : categoryItems) {
            sb.append("- ").append(item.content()).append('\n');
        }
        Files.writeString(categoriesDir.resolve(safeCategory(category) + ".md"), sb.toString());
    }

    private List<StructuredMemoryItem> readAll() throws IOException {
        if (!Files.exists(itemsDir)) {
            return List.of();
        }
        List<StructuredMemoryItem> items = new ArrayList<>();
        try (Stream<Path> stream = Files.list(itemsDir)) {
            for (Path file : stream.filter(path -> path.getFileName().toString().endsWith(".json")).toList()) {
                items.add(MAPPER.readValue(file.toFile(), new TypeReference<>() {}));
            }
        }
        return items;
    }

    private String safeCategory(String category) {
        return category.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "-");
    }
}
