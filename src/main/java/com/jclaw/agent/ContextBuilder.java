package com.jclaw.agent;

import com.jclaw.agent.context.*;
import com.jclaw.session.Message;
import com.jclaw.skills.SkillsLoader;
import com.jclaw.tools.Tool;
import com.jclaw.tools.ToolRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Builds the runtime system context and provider messages.
 * <p>
 * Internally assembles {@link ContextPart} instances, applies {@link ContextFilter} trust/provenance
 * filtering, then flattens the accepted parts into a {@code List<Message>} for the LLM provider.
 */
public class ContextBuilder {
    private static final Logger log = LoggerFactory.getLogger(ContextBuilder.class);
    private static final DateTimeFormatter NOW_FORMAT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm (EEEE)", Locale.ENGLISH);

    /** Categories that are merged into the single system {@link Message}. */
    private static final List<String> SYSTEM_CATEGORIES = List.of(
        "system", "bootstrap", "skills", "memory", "session_metadata", "summary"
    );

    private final Path workspace;
    private final SkillsLoader skillsLoader;
    private final MemoryStore memoryStore;
    private final ToolRegistry tools;
    private final TrustPolicy policy;
    private final ContextFilter contextFilter;

    /** Constructs with the default permissive trust policy (backward-compatible). */
    public ContextBuilder(String workspace, ToolRegistry tools) {
        this(workspace, tools, null);
    }

    /** Constructs with an explicit trust policy. Null policy falls back to permissive. */
    public ContextBuilder(String workspace, ToolRegistry tools, TrustPolicy policy) {
        this.workspace = Path.of(workspace).toAbsolutePath().normalize();
        this.tools = tools;
        this.policy = policy != null ? policy : TrustPolicy.permissive();
        this.contextFilter = new ContextFilter(this.policy);
        this.skillsLoader = new SkillsLoader(
            workspace,
            getGlobalConfigDir().toString(),
            resolveBuiltinSkillsDir().toString()
        );
        this.memoryStore = new MemoryStore(workspace);
    }

    public List<Message> buildMessages(List<Message> history, String summary, String currentMessage,
                                       String sessionKey) {
        return buildMessages(history, summary, 0, currentMessage, sessionKey);
    }

    public List<Message> buildMessages(List<Message> history, String summary, int summarizationRounds,
                                       String currentMessage, String sessionKey) {
        List<ContextPart> parts = buildContextParts(history, summary, summarizationRounds, currentMessage, sessionKey);
        List<ContextPart> filtered = contextFilter.filter(parts);
        return assembleMessages(filtered);
    }

    public List<Message> buildMessages(List<Message> history, String currentMessage, String sessionKey) {
        return buildMessages(history, "", 0, currentMessage, sessionKey);
    }

    /**
     * Builds context for a heartbeat/cron-triggered request.
     * Identical to {@link #buildMessages} but wraps the trigger as a
     * {@link HeartbeatTriggerPart} (trust 1.0) instead of a channel-based {@link UserInputPart}.
     */
    public List<Message> buildHeartbeatMessages(String triggerMessage, String sessionKey) {
        List<ContextPart> parts = new ArrayList<>();
        parts.add(new SystemIdentityPart(buildIdentitySection()));
        parts.addAll(loadBootstrapFileParts());

        String skills = skillsLoader.buildSkillsSummary();
        if (!skills.isBlank()) {
            parts.add(new SkillsPart("# Skills\n\n"
                + "The following skills extend your capabilities. "
                + "To activate a skill, call the use_skill tool with the skill name. "
                + "That activation applies to the current assistant tool-execution turn; use clear_skill to drop it early, and call use_skill again on later turns if you still need it. "
                + "You may read its SKILL.md file for guidance, but reading the file alone does not activate it.\n\n"
                + skills));
        }

        String memoryContext = memoryStore.getMemoryContext();
        if (!memoryContext.isBlank()) {
            parts.add(new MemoryPart("combined", memoryContext, policy.memoryTrust()));
        }

        SessionContext session = parseSession(sessionKey);
        if (session != null) {
            String metaContent = "## Current Session\n"
                + "Channel: " + session.channel() + "\n"
                + "Chat ID: " + session.chatId();
            parts.add(new SessionMetadataPart(session.channel(), session.chatId(), metaContent));
        }

        parts.add(new HeartbeatTriggerPart(triggerMessage == null ? "" : triggerMessage));

        List<ContextPart> filtered = contextFilter.filter(parts);
        return assembleMessages(filtered);
    }

    /**
     * Assembles all context components as tagged {@link ContextPart} instances.
     * This method is package-private to support testing.
     */
    List<ContextPart> buildContextParts(List<Message> history, String summary,
                                        String currentMessage, String sessionKey) {
        return buildContextParts(history, summary, 0, currentMessage, sessionKey);
    }

    List<ContextPart> buildContextParts(List<Message> history, String summary, int summarizationRounds,
                                        String currentMessage, String sessionKey) {
        List<ContextPart> parts = new ArrayList<>();

        // 1. System identity — always trust 1.0
        parts.add(new SystemIdentityPart(buildIdentitySection()));

        // 2. Bootstrap files — one ContextPart per file for independent filtering
        parts.addAll(loadBootstrapFileParts());

        // 3. Skills
        String skills = skillsLoader.buildSkillsSummary();
        if (!skills.isBlank()) {
            parts.add(new SkillsPart("# Skills\n\n"
                + "The following skills extend your capabilities. "
                + "To activate a skill, call the use_skill tool with the skill name. "
                + "That activation applies to the current assistant tool-execution turn; use clear_skill to drop it early, and call use_skill again on later turns if you still need it. "
                + "You may read its SKILL.md file for guidance, but reading the file alone does not activate it.\n\n"
                + skills));
        }

        // 4. Memory context
        String memoryContext = memoryStore.getMemoryContext();
        if (!memoryContext.isBlank()) {
            parts.add(new MemoryPart("combined", memoryContext, policy.memoryTrust()));
        }

        // 5. Session metadata
        SessionContext session = parseSession(sessionKey);
        if (session != null) {
            String metaContent = "## Current Session\n"
                + "Channel: " + session.channel() + "\n"
                + "Chat ID: " + session.chatId();
            parts.add(new SessionMetadataPart(session.channel(), session.chatId(), metaContent));
        }

        // 6. Rolling summary of prior conversation
        if (summary != null && !summary.isBlank()) {
            parts.add(new SummaryPart("## Summary of Previous Conversation\n\n" + summary,
                    Math.max(0, summarizationRounds)));
        }

        // 7. Historical messages — one ContextPart per message, trust captured at assembly time
        for (Message msg : sanitizeHistory(history)) {
            parts.add(HistoryMessagePart.of(msg));
        }

        // 8. Current user input — trust varies by channel
        String channel = session != null ? session.channel() : "cli";
        double userTrust = policy.channelTrustFor(channel);
        parts.add(new UserInputPart(channel, currentMessage == null ? "" : currentMessage, userTrust));

        return parts;
    }

    /**
     * Flattens filtered context parts into a {@code List<Message>} for the LLM provider.
     * <p>
     * System-category parts are joined into a single system message with {@code \n\n---\n\n}
     * separators. History parts are returned as their original {@link Message} objects.
     * User-input and heartbeat parts become user {@link Message} objects.
     */
    List<Message> assembleMessages(List<ContextPart> filtered) {
        List<Message> messages = new ArrayList<>();
        List<String> systemContentParts = new ArrayList<>();
        List<ContextPart> nonSystemParts = new ArrayList<>();

        for (ContextPart part : filtered) {
            if (SYSTEM_CATEGORIES.contains(part.category())) {
                systemContentParts.add(part.content());
            } else {
                nonSystemParts.add(part);
            }
        }

        if (!systemContentParts.isEmpty()) {
            messages.add(new Message("system", String.join("\n\n---\n\n", systemContentParts)));
        }

        for (ContextPart part : nonSystemParts) {
            switch (part) {
                case HistoryMessagePart hp  -> messages.add(hp.message());
                case UserInputPart up       -> messages.add(new Message("user", up.content()));
                case HeartbeatTriggerPart ht -> messages.add(new Message("user", ht.content()));
                default -> log.warn("Unexpected non-system ContextPart in assembly: category={}",
                        part.category());
            }
        }

        return messages;
    }

    private String buildIdentitySection() {
        String now = LocalDateTime.now().format(NOW_FORMAT);
        String runtime = System.getProperty("os.name")
            + " " + System.getProperty("os.arch")
            + ", Java " + System.getProperty("java.version");
        String workspacePath = workspace.toString();
        String toolsSection = buildToolsSection();

        return String.format("""
            # jclaw

            You are jclaw, a helpful AI assistant.

            ## Current Time
            %s

            ## Runtime
            %s

            ## Workspace
            Your workspace is at: %s
            - Memory: %s
            - Daily Notes: %s
            - Skills: %s

            %s

            ## Important Rules

            1. ALWAYS use tools - When you need to perform an action (send messages, execute commands, edit files, fetch web data), call the appropriate tool.
            2. Be helpful and accurate - When using tools, briefly explain what you are doing.
            3. Memory - When remembering something, write to %s
            """,
            now,
            runtime,
            workspacePath,
            workspace.resolve("memory").resolve("MEMORY.md"),
            workspace.resolve("memory").resolve("YYYYMM").resolve("YYYYMMDD.md"),
            workspace.resolve("skills").resolve("{skill-name}").resolve("SKILL.md"),
            toolsSection,
            workspace.resolve("memory").resolve("MEMORY.md"));
    }

    private String buildToolsSection() {
        if (tools == null || tools.getAllTools().isEmpty()) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("## Available Tools\n\n");
        sb.append("CRITICAL: You must use tools to perform actions. Do not pretend to execute them.\n\n");
        sb.append("You have access to the following tools:\n\n");

        for (Tool tool : tools.getAllTools()) {
            sb.append("- `")
                .append(tool.name())
                .append("` - ")
                .append(tool.description())
                .append('\n');
        }
        return sb.toString().trim();
    }

    private List<BootstrapFilePart> loadBootstrapFileParts() {
        String[] bootstrapFiles = {
            "AGENTS.md",
            "AGENT.md",
            "SOUL.md",
            "USER.md",
            "IDENTITY.md"
        };

        List<BootstrapFilePart> result = new ArrayList<>();
        for (String filename : bootstrapFiles) {
            Path file = workspace.resolve(filename);
            if (!Files.exists(file) || !Files.isRegularFile(file)) {
                continue;
            }

            try {
                String content = Files.readString(file).trim();
                if (!content.isEmpty()) {
                    String formatted = "## " + filename + "\n\n" + content;
                    result.add(new BootstrapFilePart(filename, formatted, policy.bootstrapFileTrust()));
                }
            } catch (IOException e) {
                log.warn("Failed to read bootstrap file {}", file, e);
            }
        }
        return result;
    }

    private List<Message> sanitizeHistory(List<Message> history) {
        if (history == null || history.isEmpty()) {
            return List.of();
        }

        int start = 0;
        while (start < history.size()) {
            Message message = history.get(start);
            if (!"tool".equalsIgnoreCase(message.role())) {
                break;
            }
            start++;
        }

        if (start > 0) {
            log.debug("Removed {} orphaned leading tool messages from history", start);
        }

        return new ArrayList<>(history.subList(start, history.size()));
    }

    private SessionContext parseSession(String sessionKey) {
        if (sessionKey == null || sessionKey.isBlank()) {
            return null;
        }

        int separator = sessionKey.indexOf(':');
        if (separator <= 0 || separator >= sessionKey.length() - 1) {
            return null;
        }

        return new SessionContext(
            sessionKey.substring(0, separator),
            sessionKey.substring(separator + 1)
        );
    }

    private Path getGlobalConfigDir() {
        return Path.of(System.getProperty("user.home"), ".jclaw");
    }

    private Path resolveBuiltinSkillsDir() {
        return Path.of("").toAbsolutePath().resolve("skills").normalize();
    }

    /** Parsed components of a session key ({@code channel:chatId}). */
    record SessionContext(String channel, String chatId) {}
}
