package com.jclaw.agent.context;

/**
 * Content loaded from a bootstrap file in the workspace (AGENTS.md, SOUL.md, etc.).
 * Trust is configurable — local files are high-trust but operator-controlled.
 */
public record BootstrapFilePart(String filename, String content, double trust) implements ContextPart {
    public BootstrapFilePart {
        if (trust < 0.0 || trust > 1.0) {
            throw new IllegalArgumentException("trust must be in [0.0, 1.0], got: " + trust);
        }
    }

    @Override
    public String provenance() { return "bootstrap_file:" + filename; }

    @Override
    public String category() { return "bootstrap"; }
}
