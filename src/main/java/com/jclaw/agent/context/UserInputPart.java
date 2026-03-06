package com.jclaw.agent.context;

/**
 * The current user message. Trust depends on the channel it arrived from.
 */
public record UserInputPart(String channel, String content, double trust) implements ContextPart {
    public UserInputPart {
        if (trust < 0.0 || trust > 1.0) {
            throw new IllegalArgumentException("trust must be in [0.0, 1.0], got: " + trust);
        }
    }

    @Override
    public String provenance() { return "user_input:" + channel; }

    @Override
    public String category() { return "user_input"; }
}
