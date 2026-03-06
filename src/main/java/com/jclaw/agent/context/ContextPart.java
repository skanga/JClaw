package com.jclaw.agent.context;

/**
 * A discrete unit of context assembled for an LLM request.
 * Each part carries provenance (where it came from) and a trust score
 * indicating how reliable the content is.
 */
public sealed interface ContextPart permits
        SystemIdentityPart,
        BootstrapFilePart,
        SkillsPart,
        MemoryPart,
        SessionMetadataPart,
        SummaryPart,
        HistoryMessagePart,
        UserInputPart,
        ToolResultPart,
        HeartbeatTriggerPart {

    /** Human-readable origin descriptor, e.g. "bootstrap_file:SOUL.md" */
    String provenance();

    /** Trust score from 0.0 (untrusted) to 1.0 (fully trusted) */
    double trust();

    /** The actual text content */
    String content();

    /** Category for filtering rules, e.g. "system", "bootstrap", "memory", "user_input" */
    String category();
}
