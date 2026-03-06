package com.jclaw.agent.context;

/**
 * Content from the memory store (long-term MEMORY.md or daily notes).
 * Trust is configurable — agent-written content can accumulate errors over time.
 */
public record MemoryPart(String memoryType, String content, double trust) implements ContextPart {
    public MemoryPart {
        if (trust < 0.0 || trust > 1.0) {
            throw new IllegalArgumentException("trust must be in [0.0, 1.0], got: " + trust);
        }
    }

    @Override
    public String provenance() { return "memory_store:" + memoryType; }

    @Override
    public String category() { return "memory"; }
}
