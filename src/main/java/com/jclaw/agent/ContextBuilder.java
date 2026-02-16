package com.jclaw.agent;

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
 */
public class ContextBuilder {
    private static final Logger log = LoggerFactory.getLogger(ContextBuilder.class);
    private static final DateTimeFormatter NOW_FORMAT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm (EEEE)", Locale.ENGLISH);

    private final Path workspace;
    private final SkillsLoader skillsLoader;
    private final MemoryStore memoryStore;
    private final ToolRegistry tools;

    public ContextBuilder(String workspace, ToolRegistry tools) {
        this.workspace = Path.of(workspace).toAbsolutePath().normalize();
        this.tools = tools;
        this.skillsLoader = new SkillsLoader(
            workspace,
            getGlobalConfigDir().toString(),
            resolveBuiltinSkillsDir().toString()
        );
        this.memoryStore = new MemoryStore(workspace);
    }

    public List<Message> buildMessages(List<Message> history, String summary, String currentMessage, String sessionKey) {
        List<Message> messages = new ArrayList<>();
        String systemPrompt = buildSystemPrompt();

        SessionContext session = parseSession(sessionKey);
        if (session != null) {
            systemPrompt += "\n\n## Current Session\n"
                + "Channel: " + session.channel + "\n"
                + "Chat ID: " + session.chatId;
        }

        if (summary != null && !summary.isBlank()) {
            systemPrompt += "\n\n## Summary of Previous Conversation\n\n" + summary;
        }

        messages.add(new Message("system", systemPrompt));
        messages.addAll(sanitizeHistory(history));
        messages.add(new Message("user", currentMessage == null ? "" : currentMessage));

        return messages;
    }

    public List<Message> buildMessages(List<Message> history, String currentMessage, String sessionKey) {
        return buildMessages(history, "", currentMessage, sessionKey);
    }

    private String buildSystemPrompt() {
        List<String> parts = new ArrayList<>();
        parts.add(buildIdentitySection());

        String bootstrap = loadBootstrapFiles();
        if (!bootstrap.isBlank()) {
            parts.add(bootstrap);
        }

        String skills = skillsLoader.buildSkillsSummary();
        if (!skills.isBlank()) {
            parts.add("# Skills\n\n"
                + "The following skills extend your capabilities. "
                + "To use a skill, read its SKILL.md file using the read_file tool.\n\n"
                + skills);
        }

        String memoryContext = memoryStore.getMemoryContext();
        if (!memoryContext.isBlank()) {
            parts.add(memoryContext);
        }

        return String.join("\n\n---\n\n", parts);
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

    private String loadBootstrapFiles() {
        StringBuilder result = new StringBuilder();
        String[] bootstrapFiles = {
            "AGENTS.md",
            "AGENT.md",
            "SOUL.md",
            "USER.md",
            "IDENTITY.md"
        };

        for (String filename : bootstrapFiles) {
            Path file = workspace.resolve(filename);
            if (!Files.exists(file) || !Files.isRegularFile(file)) {
                continue;
            }

            try {
                String content = Files.readString(file).trim();
                if (!content.isEmpty()) {
                    result.append("## ")
                        .append(filename)
                        .append("\n\n")
                        .append(content)
                        .append("\n\n");
                }
            } catch (IOException e) {
                log.warn("Failed to read bootstrap file {}", file, e);
            }
        }

        return result.toString().trim();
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

        String channel = sessionKey.substring(0, separator);
        String chatId = sessionKey.substring(separator + 1);
        return new SessionContext(channel, chatId);
    }

    private Path getGlobalConfigDir() {
        return Path.of(System.getProperty("user.home"), ".jclaw");
    }

    private Path resolveBuiltinSkillsDir() {
        return Path.of("").toAbsolutePath().resolve("skills").normalize();
    }

    private static class SessionContext {
        private final String channel;
        private final String chatId;

        private SessionContext(String channel, String chatId) {
            this.channel = channel;
            this.chatId = chatId;
        }
    }
}
