package com.jclaw.agent;

import java.util.List;
import java.util.Locale;

public class MemoryPromotionPolicy {
    private final int candidatePromotionThreshold;

    public MemoryPromotionPolicy(int candidatePromotionThreshold) {
        this.candidatePromotionThreshold = Math.max(1, candidatePromotionThreshold);
    }

    public boolean shouldPromote(CandidateMemoryItem item) {
        return item != null && item.promotionCount() >= candidatePromotionThreshold;
    }

    public List<String> findConflictingDurableIds(
        List<StructuredMemoryItem> existing,
        String category,
        String content
    ) {
        if (existing == null || existing.isEmpty() || category == null || content == null || content.isBlank()) {
            return List.of();
        }
        String incomingKey = contradictionKey(category, content);
        if (incomingKey == null) {
            return List.of();
        }
        return existing.stream()
            .filter(item -> category.equalsIgnoreCase(item.category()))
            .filter(item -> !normalizeContent(item.content()).equals(normalizeContent(content)))
            .filter(item -> incomingKey.equals(contradictionKey(item.category(), item.content())))
            .map(StructuredMemoryItem::id)
            .toList();
    }

    private String contradictionKey(String category, String content) {
        String normalizedCategory = category.toLowerCase(Locale.ROOT);
        String normalizedContent = normalizeContent(content);
        if ("identity".equals(normalizedCategory)) {
            return "identity";
        }
        if (!"preferences".equals(normalizedCategory) && !"general".equals(normalizedCategory)) {
            return null;
        }
        if (normalizedContent.contains("prefer concise responses") || normalizedContent.contains("prefer detailed responses")) {
            return "response_style";
        }
        String suffix = suffixAfter(normalizedContent, "always ask before ");
        if (suffix != null) {
            return "ask_before:" + suffix;
        }
        suffix = suffixAfter(normalizedContent, "never ask before ");
        if (suffix != null) {
            return "ask_before:" + suffix;
        }
        suffix = suffixAfter(normalizedContent, "always ");
        if (suffix != null) {
            return "always_never:" + suffix;
        }
        suffix = suffixAfter(normalizedContent, "never ");
        if (suffix != null) {
            return "always_never:" + suffix;
        }
        return null;
    }

    private String suffixAfter(String normalizedContent, String prefix) {
        if (!normalizedContent.startsWith(prefix)) {
            return null;
        }
        String suffix = normalizedContent.substring(prefix.length()).trim();
        return suffix.isBlank() ? null : suffix;
    }

    private String normalizeContent(String content) {
        return content == null ? "" : content
            .toLowerCase(Locale.ROOT)
            .replaceAll("[^a-z0-9]+", " ")
            .trim();
    }
}
