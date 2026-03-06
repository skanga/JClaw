package com.jclaw.agent.context;

/**
 * The system-generated identity section: title, time, runtime info, workspace, tools list.
 * Always fully trusted — JClaw generates this itself.
 */
public record SystemIdentityPart(String content) implements ContextPart {
    @Override
    public String provenance() { return "system_generated:identity"; }

    @Override
    public double trust() { return 1.0; }

    @Override
    public String category() { return "system"; }
}
