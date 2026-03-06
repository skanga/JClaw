package com.jclaw.agent.context;

/**
 * A rolling summary of condensed prior conversation.
 * Trust degrades with each summarization round due to lossy compression.
 */
public record SummaryPart(String content, int summarizationRounds) implements ContextPart {
    public SummaryPart {
        if (summarizationRounds < 0) {
            throw new IllegalArgumentException("summarizationRounds must be >= 0, got: " + summarizationRounds);
        }
    }

    @Override
    public String provenance() { return "session_summary"; }

    @Override
    public double trust() {
        return Math.max(0.5, 0.9 - (summarizationRounds * 0.1));
    }

    @Override
    public String category() { return "summary"; }
}
