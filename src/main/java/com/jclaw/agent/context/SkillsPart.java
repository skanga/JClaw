package com.jclaw.agent.context;

/**
 * The skills summary section listing available skills from the skills loader.
 */
public record SkillsPart(String content) implements ContextPart {
    @Override
    public String provenance() { return "skills_loader"; }

    @Override
    public double trust() { return 0.9; }

    @Override
    public String category() { return "skills"; }
}
