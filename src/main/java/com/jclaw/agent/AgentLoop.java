package com.jclaw.agent;

import com.jclaw.config.Config;
import com.jclaw.cron.CronService;
import com.jclaw.providers.LLMProvider;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.session.SessionManager;
import com.jclaw.tools.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;

public class AgentLoop {
    private static final Logger log = LoggerFactory.getLogger(AgentLoop.class);
    private static final int MAX_ITERATIONS = 20;
    private static final int DEFAULT_CONTEXT_WINDOW = 8192;
    private static final int SUMMARY_HISTORY_THRESHOLD = 20;
    private static final int SUMMARY_KEEP_LAST = 4;

    private final SessionManager sessionManager;
    private final ToolRegistry toolRegistry;
    private final LLMProvider provider;
    private final int maxIterations;
    private final int contextWindow;
    private final MessageTool messageTool;
    private final ContextBuilder contextBuilder;
    private final Set<String> summarizing;
    private volatile MessageTool.SendCallback messageSendCallback;

    public AgentLoop(String workspace, Config config, LLMProvider provider) {
        this.provider = provider;
        this.sessionManager = new SessionManager(workspace);
        this.messageTool = new MessageTool();
        this.toolRegistry = createToolRegistry(workspace, config, messageTool);
        this.contextBuilder = new ContextBuilder(workspace, toolRegistry);
        this.maxIterations = config.agents() != null && config.agents().defaults() != null
            ? config.agents().defaults().maxToolIterations()
            : MAX_ITERATIONS;
        this.contextWindow = config.agents() != null && config.agents().defaults() != null
            ? config.agents().defaults().maxTokens()
            : DEFAULT_CONTEXT_WINDOW;
        this.summarizing = ConcurrentHashMap.newKeySet();
        installAsyncCallbacks();
    }

    private ToolRegistry createToolRegistry(String workspace, Config config, MessageTool messageTool) {
        ToolRegistry registry = createBaseToolRegistry(workspace, config, messageTool);

        // Subagents run with the base registry only to avoid spawn/subagent recursion.
        ToolRegistry subagentTools = createBaseToolRegistry(workspace, config, new MessageTool());

        registry.register(new SpawnTool(provider, subagentTools));
        registry.register(new SubagentTool(provider, subagentTools, maxIterations(config)));

        return registry;
    }

    private int maxIterations(Config config) {
        return config.agents() != null && config.agents().defaults() != null
            ? config.agents().defaults().maxToolIterations()
            : MAX_ITERATIONS;
    }

    private ToolRegistry createBaseToolRegistry(String workspace, Config config, MessageTool messageTool) {
        boolean restrict = config.agents().defaults().restrictToWorkspace();
        ToolRegistry registry = new ToolRegistry();

        // Filesystem tools
        registry.register(new ReadFileTool(workspace, restrict));
        registry.register(new WriteFileTool(workspace, restrict));
        registry.register(new ListDirTool(workspace, restrict));
        registry.register(new EditFileTool(workspace, restrict));
        registry.register(new AppendFileTool(workspace, restrict));
        registry.register(new ExecTool(workspace, restrict));

        // Web search tool
        registerWebSearchTool(registry, config);

        // Web fetch tool (always enabled)
        registry.register(new WebFetchTool(50000));

        // Transcription tool (Groq)
        registerTranscriptionTool(registry, config);

        // Direct message tool for explicit user notifications.
        registry.register(messageTool);

        return registry;
    }

    private void registerTranscriptionTool(ToolRegistry registry, Config config) {
        if (config.providers() == null || config.providers().groq() == null) {
            return;
        }

        String groqApiKey = config.providers().groq().apiKey();
        if (groqApiKey != null && !groqApiKey.isEmpty()) {
            registry.register(new TranscriptionTool(groqApiKey));
            log.info("Transcription tool registered (Groq)");
        }
    }

    private void registerWebSearchTool(ToolRegistry registry, Config config) {
        if (config.tools() == null || config.tools().web() == null) {
            return;
        }

        var webConfig = config.tools().web();
        SearchProvider provider = null;
        int maxResults = 5;

        // Priority: Brave > DuckDuckGo
        if (webConfig.brave() != null && webConfig.brave().enabled() &&
            webConfig.brave().apiKey() != null && !webConfig.brave().apiKey().isEmpty()) {
            provider = new BraveSearchProvider(webConfig.brave().apiKey());
            maxResults = webConfig.brave().maxResults() > 0 ? webConfig.brave().maxResults() : 5;
        } else if (webConfig.duckduckgo() != null && webConfig.duckduckgo().enabled()) {
            provider = new DuckDuckGoSearchProvider();
            maxResults = webConfig.duckduckgo().maxResults() > 0 ? webConfig.duckduckgo().maxResults() : 5;
        }

        if (provider != null) {
            registry.register(new WebSearchTool(provider, maxResults));
        }
    }

    public String processDirect(String userMessage, String sessionKey) {
        return processDirect(userMessage, sessionKey, ExecutionContext.none());
    }

    public String processDirect(String userMessage, String sessionKey, ExecutionContext context) {
        ExecutionContext requestContext = context == null ? ExecutionContext.none() : context;

        updateToolContexts(sessionKey);

        // Build runtime context messages (system + history + current user message)
        List<Message> history = sessionManager.getMessages(sessionKey);
        String summary = sessionManager.getSummary(sessionKey);
        List<Message> messages = contextBuilder.buildMessages(history, summary, userMessage, sessionKey);

        // Persist user message in session history
        sessionManager.addMessage(sessionKey, new Message("user", userMessage));

        // Run iterative LLM loop with tool execution
        String finalContent;
        boolean providerFailed = false;
        try {
            finalContent = runLLMIterationLoop(messages, sessionKey, requestContext);
        } catch (ProviderCallFailedException e) {
            providerFailed = true;
            finalContent = formatProviderFailureMessage(e.getMessage());
            log.error("Provider call failed for session {}: {}", sessionKey, e.getMessage());
        } catch (CancellationException e) {
            providerFailed = true;
            finalContent = formatCancellationMessage(e.getMessage());
            log.warn("Request cancelled for session {}: {}", sessionKey, e.getMessage());
        }

        // Save final assistant message
        if (!providerFailed && finalContent != null && !finalContent.isEmpty()) {
            sessionManager.addMessage(sessionKey, new Message("assistant", finalContent));
        }

        // Save session (atomically) - log error but don't fail the request
        try {
            sessionManager.saveSession(sessionKey);
        } catch (Exception e) {
            log.error("Failed to save session {} - conversation may be lost on restart", sessionKey, e);
            // Continue - user still gets their response even if save failed
        }

        if (!providerFailed) {
            maybeSummarize(sessionKey);
        }

        if (providerFailed) {
            return finalContent != null ? finalContent : "";
        }
        if (messageTool.hasSentInRound()) {
            return "";
        }
        return finalContent != null ? finalContent : "";
    }

    /**
     * Process a heartbeat prompt without loading session history.
     * Matches Go behavior where each heartbeat invocation is context-independent.
     */
    public String processHeartbeat(String userMessage, String channel, String chatId) {
        return processHeartbeat(userMessage, channel, chatId, ExecutionContext.none());
    }

    public String processHeartbeat(String userMessage, String channel, String chatId, ExecutionContext context) {
        ExecutionContext requestContext = context == null ? ExecutionContext.none() : context;

        String effectiveChannel = (channel == null || channel.isBlank()) ? "cli" : channel;
        String effectiveChatId = (chatId == null || chatId.isBlank()) ? "direct" : chatId;

        setToolContext(effectiveChannel, effectiveChatId);

        String promptSessionKey = effectiveChannel + ":" + effectiveChatId;
        List<Message> messages = contextBuilder.buildMessages(List.of(), "", userMessage, promptSessionKey);

        String heartbeatSessionKey = "heartbeat";
        sessionManager.addMessage(heartbeatSessionKey, new Message("user", userMessage));

        String finalContent;
        boolean providerFailed = false;
        try {
            finalContent = runLLMIterationLoop(messages, heartbeatSessionKey, requestContext);
        } catch (ProviderCallFailedException e) {
            providerFailed = true;
            finalContent = formatProviderFailureMessage(e.getMessage());
            log.error("Heartbeat provider call failed: {}", e.getMessage());
        } catch (CancellationException e) {
            providerFailed = true;
            finalContent = formatCancellationMessage(e.getMessage());
            log.warn("Heartbeat request cancelled: {}", e.getMessage());
        }

        if (!providerFailed && finalContent != null && !finalContent.isEmpty()) {
            sessionManager.addMessage(heartbeatSessionKey, new Message("assistant", finalContent));
        }

        try {
            sessionManager.saveSession(heartbeatSessionKey);
        } catch (Exception e) {
            log.error("Failed to save heartbeat session", e);
        }

        if (providerFailed) {
            return finalContent != null ? finalContent : "";
        }
        if (messageTool.hasSentInRound()) {
            return "";
        }
        return finalContent != null ? finalContent : "";
    }

    /**
     * Runs the iterative LLM loop with tool execution.
     * Continues calling LLM -> execute tools -> add results -> repeat until no more tool calls.
     */
    private String runLLMIterationLoop(List<Message> messages, String sessionKey, ExecutionContext context) {
        List<Message> workingMessages = new java.util.ArrayList<>(messages);
        String finalContent = "";
        int iteration = 0;
        ExecutionContext requestContext = context == null ? ExecutionContext.none() : context;

        while (iteration < maxIterations) {
            requestContext.throwIfCancelled();
            iteration++;
            log.debug("LLM iteration {}/{}", iteration, maxIterations);

            // Call LLM with current messages and available tools
            LLMProvider.LLMResponse response = provider.generate(
                workingMessages,
                toolRegistry.getAllTools().stream().toList(),
                requestContext
            );
            if (response == null) {
                throw new ProviderCallFailedException("provider returned an empty response");
            }
            if (isErrorStopReason(response.stopReason())) {
                throw new ProviderCallFailedException(normalizeProviderError(response.content()));
            }

            // Check if LLM wants to use tools
            if (response.toolCalls() == null || response.toolCalls().isEmpty()) {
                // No tool calls - we're done, this is the final answer
                finalContent = response.content();
                log.info("LLM responded without tool calls (iteration {})", iteration);
                break;
            }

            // LLM wants to use tools
            log.info("LLM requested {} tool call(s): {}",
                response.toolCalls().size(),
                response.toolCalls().stream()
                    .map(LLMProvider.ToolCall::name)
                    .toList());

            // Add assistant message with tool calls to conversation
            Message assistantMsg = new Message(
                "assistant",
                response.content(),
                response.toolCalls(),
                null
            );
            workingMessages.add(assistantMsg);
            sessionManager.addMessage(sessionKey, assistantMsg);

            // Execute each tool call and add results
            for (LLMProvider.ToolCall toolCall : response.toolCalls()) {
                requestContext.throwIfCancelled();
                log.info("Executing tool: {}({})",
                    toolCall.name(),
                    truncate(toolCall.arguments().toString(), 100));

                // Execute the tool
                Tool tool = toolRegistry.getTool(toolCall.name());
                ToolResult result;

                if (tool != null) {
                    try {
                        Map<String, Object> arguments =
                            toolCall.arguments() == null ? Map.of() : toolCall.arguments();
                        result = tool.execute(arguments, requestContext);
                    } catch (Exception e) {
                        log.error("Tool execution failed: {}", toolCall.name(), e);
                        result = ToolResult.error("Tool execution failed: " + e.getMessage(), e);
                    }
                } else {
                    log.warn("Tool not found: {}", toolCall.name());
                    result = ToolResult.error("Tool not found: " + toolCall.name());
                }

                // Note: ForUser content is NOT saved to session (matches Go behavior)
                // Go sends it via bus conditionally, but doesn't persist to history
                // to avoid polluting future LLM context with tool feedback messages
                if (result.shouldNotifyUser()) {
                    log.info("Tool {} has user feedback (not saved to session): {}",
                        toolCall.name(), truncate(result.forUser(), 100));
                }

                // Handle async operations
                if (result.async()) {
                    installAsyncCallback(tool);
                    log.info("Tool {} running async, completion callback registered", toolCall.name());
                }

                // Log underlying error if present
                if (result.error() != null) {
                    log.error("Tool {} error details", toolCall.name(), result.error());
                }

                // Determine content for LLM (use rich forLLM field with fallback)
                String contentForLLM = result.getContentForLLM();
                if (result.isError() && !contentForLLM.startsWith("Error:")) {
                    contentForLLM = "Error: " + contentForLLM;
                }

                log.debug("Tool {} result for LLM: {}", toolCall.name(), truncate(contentForLLM, 150));

                // Add tool result message to conversation (LLM context)
                Message toolResultMsg = new Message(
                    "tool",
                    contentForLLM,
                    null,
                    toolCall.id()
                );
                workingMessages.add(toolResultMsg);
                sessionManager.addMessage(sessionKey, toolResultMsg);
            }

            // Loop continues - next iteration will call LLM with tool results
        }

        if (iteration >= maxIterations) {
            log.warn("Reached max iterations ({}) without final response", maxIterations);
            finalContent = finalContent.isEmpty()
                ? "I've completed the requested operations but reached the iteration limit."
                : finalContent;
        }

        log.info("Agent loop completed in {} iterations", iteration);
        return finalContent;
    }

    /**
     * Truncate string for logging
     */
    private String truncate(String str, int maxLen) {
        if (str == null || str.length() <= maxLen) {
            return str;
        }
        return str.substring(0, maxLen) + "...";
    }

    public int getToolCount() {
        return toolRegistry.count();
    }

    /**
     * Register a tool with the agent
     * Useful for testing and dynamic tool registration
     */
    public void registerTool(Tool tool) {
        toolRegistry.register(tool);
    }

    public void setMessageSendCallback(MessageTool.SendCallback callback) {
        this.messageSendCallback = callback;
        messageTool.setSendCallback(callback);

        Tool spawn = toolRegistry.getTool("spawn");
        if (spawn instanceof SpawnTool spawnTool) {
            spawnTool.setMessageSendCallback(callback);
        }

        Tool subagent = toolRegistry.getTool("subagent");
        if (subagent instanceof SubagentTool subagentTool) {
            subagentTool.setMessageSendCallback(callback);
        }

        installAsyncCallbacks();
    }

    public void registerCronTool(CronService cronService) {
        if (cronService == null) {
            return;
        }
        toolRegistry.register(new CronTool(cronService));
    }

    private void updateToolContexts(String sessionKey) {
        if (sessionKey == null || sessionKey.isBlank()) {
            setToolContext("cli", "default");
            return;
        }

        int separator = sessionKey.indexOf(':');
        if (separator <= 0 || separator == sessionKey.length() - 1) {
            setToolContext("cli", "default");
            return;
        }

        String channel = sessionKey.substring(0, separator);
        String chatId = sessionKey.substring(separator + 1);
        setToolContext(channel, chatId);
    }

    private void setToolContext(String channel, String chatId) {
        updateToolContext("message", channel, chatId);
        updateToolContext("spawn", channel, chatId);
        updateToolContext("subagent", channel, chatId);
        updateToolContext("cron", channel, chatId);
    }

    private void updateToolContext(String toolName, String channel, String chatId) {
        Tool tool = toolRegistry.getTool(toolName);
        if (tool instanceof ContextualTool contextualTool) {
            contextualTool.setContext(channel, chatId);
        }
    }

    private void installAsyncCallbacks() {
        installAsyncCallback(toolRegistry.getTool("spawn"));
    }

    private void installAsyncCallback(Tool tool) {
        if (tool instanceof SpawnTool spawnTool) {
            spawnTool.setCompletionCallback(this::handleSpawnCompletion);
        }
    }

    private void handleSpawnCompletion(SpawnTool.SubagentTask task, ToolResult result) {
        String sessionKey = buildSessionKey(task.originChannel, task.originChatId, task.id);
        String llmContent = result.getContentForLLM();
        if (!llmContent.isBlank()) {
            sessionManager.addMessage(sessionKey, new Message("assistant", llmContent));
        }

        try {
            sessionManager.saveSession(sessionKey);
        } catch (Exception e) {
            log.error("Failed to persist async spawn result for session {}", sessionKey, e);
        }

        if (!result.shouldNotifyUser()) {
            return;
        }

        MessageTool.SendCallback callback = messageSendCallback;
        if (callback == null) {
            log.debug("Async spawn completion has user content but send callback is not configured");
            return;
        }

        if (!hasText(task.originChannel) || !hasText(task.originChatId)) {
            log.warn("Async spawn completion missing delivery target for task {}", task.id);
            return;
        }

        try {
            callback.send(task.originChannel, task.originChatId, result.forUser());
        } catch (Exception e) {
            log.error("Failed to deliver async spawn completion for task {}", task.id, e);
        }
    }

    private String buildSessionKey(String channel, String chatId, String fallbackTaskId) {
        if (hasText(channel) && hasText(chatId)) {
            return channel + ":" + chatId;
        }
        String taskId = hasText(fallbackTaskId) ? fallbackTaskId : "unknown";
        return "subagent:" + taskId;
    }

    private void maybeSummarize(String sessionKey) {
        List<Message> history = sessionManager.getMessages(sessionKey);
        int tokenEstimate = estimateTokens(history);
        int threshold = contextWindow * 75 / 100;

        if (history.size() <= SUMMARY_HISTORY_THRESHOLD && tokenEstimate <= threshold) {
            return;
        }
        if (!summarizing.add(sessionKey)) {
            return;
        }

        Thread summarizer = new Thread(() -> {
            try {
                summarizeSession(sessionKey);
            } finally {
                summarizing.remove(sessionKey);
            }
        }, "jclaw-summary-" + sanitizeThreadName(sessionKey));
        summarizer.setDaemon(true);
        summarizer.start();
    }

    private void summarizeSession(String sessionKey) {
        List<Message> history = sessionManager.getMessages(sessionKey);
        String existingSummary = sessionManager.getSummary(sessionKey);

        if (history.size() <= SUMMARY_KEEP_LAST) {
            return;
        }

        List<Message> toSummarize = history.subList(0, history.size() - SUMMARY_KEEP_LAST);
        int maxMessageTokens = Math.max(1, contextWindow / 2);
        boolean omitted = false;
        List<Message> validMessages = new java.util.ArrayList<>();

        for (Message message : toSummarize) {
            if (!isSummarizableRole(message.role())) {
                continue;
            }

            int tokens = estimateTokens(message.content()) / 4;
            if (tokens > maxMessageTokens) {
                omitted = true;
                continue;
            }
            validMessages.add(message);
        }

        if (validMessages.isEmpty()) {
            return;
        }

        String finalSummary;
        if (validMessages.size() > 10) {
            int mid = validMessages.size() / 2;
            List<Message> firstHalf = validMessages.subList(0, mid);
            List<Message> secondHalf = validMessages.subList(mid, validMessages.size());

            String s1 = summarizeBatch(firstHalf, "");
            String s2 = summarizeBatch(secondHalf, "");
            if (s1.isBlank() || s2.isBlank()) {
                finalSummary = (s1 + " " + s2).trim();
            } else {
                String mergePrompt = "Merge these two conversation summaries into one cohesive summary:\n\n1: "
                    + s1 + "\n\n2: " + s2;
                finalSummary = callSummarizer(mergePrompt);
                if (finalSummary.isBlank()) {
                    finalSummary = (s1 + " " + s2).trim();
                }
            }
        } else {
            finalSummary = summarizeBatch(validMessages, existingSummary);
        }

        if (finalSummary == null || finalSummary.isBlank()) {
            return;
        }

        if (omitted) {
            finalSummary += "\n[Note: Some oversized messages were omitted from this summary for efficiency.]";
        }

        sessionManager.setSummary(sessionKey, finalSummary);
        sessionManager.truncateHistory(sessionKey, SUMMARY_KEEP_LAST);
        try {
            sessionManager.saveSession(sessionKey);
        } catch (Exception e) {
            log.error("Failed to save summarized session {}", sessionKey, e);
        }
    }

    private String summarizeBatch(List<Message> messages, String existingSummary) {
        StringBuilder prompt = new StringBuilder(
            "Provide a concise summary of this conversation segment, preserving core context and key points.\n"
        );
        if (existingSummary != null && !existingSummary.isBlank()) {
            prompt.append("Existing context: ").append(existingSummary).append('\n');
        }
        prompt.append("\nCONVERSATION:\n");

        for (Message message : messages) {
            String role = message.role() == null ? "user" : message.role();
            String content = message.content() == null ? "" : message.content();
            prompt.append(role).append(": ").append(content).append('\n');
        }

        return callSummarizer(prompt.toString());
    }

    private String callSummarizer(String prompt) {
        try {
            ExecutionContext summarizerContext = ExecutionContext.withTimeout(java.time.Duration.ofSeconds(30));
            LLMProvider.LLMResponse response = provider.generate(
                List.of(new Message("user", prompt)),
                List.of(),
                summarizerContext
            );
            if (response == null || isErrorStopReason(response.stopReason())) {
                return "";
            }
            return response.content() == null ? "" : response.content().strip();
        } catch (CancellationException e) {
            log.warn("Conversation summarization cancelled: {}", e.getMessage());
            return "";
        } catch (Exception e) {
            log.warn("Conversation summarization failed: {}", e.getMessage());
            return "";
        }
    }

    private int estimateTokens(List<Message> messages) {
        int total = 0;
        for (Message message : messages) {
            total += estimateTokens(message.content()) / 3;
        }
        return total;
    }

    private int estimateTokens(String value) {
        if (value == null || value.isBlank()) {
            return 0;
        }
        return value.codePointCount(0, value.length());
    }

    private boolean isSummarizableRole(String role) {
        return "user".equals(role) || "assistant".equals(role);
    }

    private String sanitizeThreadName(String sessionKey) {
        if (!hasText(sessionKey)) {
            return "default";
        }
        return sessionKey.replace(':', '_').replace('/', '_').replace('\\', '_');
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private String formatProviderFailureMessage(String detail) {
        String normalized = normalizeProviderError(detail);
        return "LLM call failed: " + normalized;
    }

    private String formatCancellationMessage(String detail) {
        if (detail == null || detail.isBlank()) {
            return "Request cancelled.";
        }
        return "Request cancelled: " + detail;
    }

    private static boolean isErrorStopReason(String stopReason) {
        return stopReason != null && "error".equalsIgnoreCase(stopReason.strip());
    }

    private static String normalizeProviderError(String content) {
        if (content == null || content.isBlank()) {
            return "provider returned an unspecified error";
        }

        String normalized = content.strip();
        if (normalized.regionMatches(true, 0, "error:", 0, 6)) {
            normalized = normalized.substring(6).strip();
        }

        return normalized.isEmpty() ? "provider returned an unspecified error" : normalized;
    }

    private static final class ProviderCallFailedException extends RuntimeException {
        private ProviderCallFailedException(String message) {
            super(message == null || message.isBlank() ? "provider call failed" : message);
        }
    }
}
