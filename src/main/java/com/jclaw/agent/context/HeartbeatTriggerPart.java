package com.jclaw.agent.context;

/**
 * A trigger message from the cron/heartbeat system (scheduled tasks).
 * Always fully trusted — this is an internal system event.
 */
public record HeartbeatTriggerPart(String content) implements ContextPart {
    @Override
    public String provenance() { return "cron_trigger"; }

    @Override
    public double trust() { return 1.0; }

    @Override
    public String category() { return "heartbeat"; }
}
