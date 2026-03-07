package com.jclaw.agent;

import java.util.List;

public record StructuredMemoryItem(
    String id,
    String category,
    String content,
    double salience,
    List<String> tags
) {
    public StructuredMemoryItem {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }
}
