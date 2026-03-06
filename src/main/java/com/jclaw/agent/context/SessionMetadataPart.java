package com.jclaw.agent.context;

/**
 * Session routing metadata derived from the session key (channel name, chat ID).
 */
public record SessionMetadataPart(String channel, String chatId, String content) implements ContextPart {
    @Override
    public String provenance() { return "channel:" + channel; }

    @Override
    public double trust() { return 0.95; }

    @Override
    public String category() { return "session_metadata"; }
}
