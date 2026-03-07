package com.jclaw.agent;

import java.util.List;

public record CandidateMemoryItem(
    String id,
    String category,
    String content,
    double confidence,
    String reason,
    String captureMode,
    String sourceSession,
    String createdAt,
    String lastSeenAt,
    String expiresAt,
    int promotionCount,
    List<String> tags
) {
    public CandidateMemoryItem {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    public CandidateMemoryItem(
        String id,
        String category,
        String content,
        double confidence,
        String reason,
        String captureMode,
        String sourceSession,
        String createdAt,
        String lastSeenAt,
        String expiresAt,
        List<String> tags
    ) {
        this(id, category, content, confidence, reason, captureMode, sourceSession, createdAt, lastSeenAt, expiresAt, 1, tags);
    }
}
