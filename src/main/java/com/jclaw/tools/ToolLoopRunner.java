package com.jclaw.tools;

import com.jclaw.providers.LLMProvider;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

/**
 * Minimal iterative tool loop reusable by subagent tools.
 */
final class ToolLoopRunner {
    private static final Logger log = LoggerFactory.getLogger(ToolLoopRunner.class);

    record Result(String content, int iterations) {
    }

    private ToolLoopRunner() {
    }

    static Result run(
        LLMProvider provider,
        ToolRegistry registry,
        List<Message> initialMessages,
        int maxIterations,
        String channel,
        String chatId
    ) {
        return run(provider, registry, initialMessages, maxIterations, channel, chatId, ExecutionContext.none());
    }

    static Result run(
        LLMProvider provider,
        ToolRegistry registry,
        List<Message> initialMessages,
        int maxIterations,
        String channel,
        String chatId,
        ExecutionContext context
    ) {
        List<Message> messages = new ArrayList<>(initialMessages);
        String finalContent = "";
        int iteration = 0;
        ExecutionContext requestContext = context == null ? ExecutionContext.none() : context;

        while (iteration < maxIterations) {
            requestContext.throwIfCancelled();
            iteration++;
            LLMProvider.LLMResponse response = provider.generate(
                messages,
                registry.getAllTools().stream().toList(),
                requestContext
            );
            if (response == null) {
                throw new ProviderCallFailedException("provider returned an empty response");
            }
            if (isErrorStopReason(response.stopReason())) {
                throw new ProviderCallFailedException(normalizeProviderError(response.content()));
            }

            if (response.toolCalls() == null || response.toolCalls().isEmpty()) {
                finalContent = response.content();
                break;
            }

            messages.add(new Message("assistant", response.content(), response.toolCalls(), null));

            for (LLMProvider.ToolCall toolCall : response.toolCalls()) {
                Tool tool = registry.getTool(toolCall.name());
                ToolResult result;

                if (tool == null) {
                    result = ToolResult.error("Tool not found: " + toolCall.name());
                } else {
                    try {
                        // Inject context for ContextualTool instances (matches Go behavior)
                        if (tool instanceof ContextualTool contextualTool) {
                            contextualTool.setContext(channel, chatId);
                        }

                        Map<String, Object> arguments =
                            toolCall.arguments() == null ? Map.of() : toolCall.arguments();
                        result = tool.execute(arguments, requestContext);
                    } catch (CancellationException e) {
                        throw e;
                    } catch (Exception e) {
                        String detail = e.getMessage() != null && !e.getMessage().isBlank()
                            ? e.getMessage()
                            : e.getClass().getSimpleName();
                        log.error("Subagent tool execution failed: {} ({})", toolCall.name(), detail);
                        log.debug("Subagent tool execution failure details for {}", toolCall.name(), e);
                        result = ToolResult.error("Tool execution failed: " + e.getMessage(), e);
                    }
                }

                String contentForLLM = result.getContentForLLM();
                if (result.isError() && !contentForLLM.startsWith("Error:")) {
                    contentForLLM = "Error: " + contentForLLM;
                }

                messages.add(new Message(
                    "tool",
                    contentForLLM,
                    null,
                    toolCall.id()
                ));
            }
        }

        if (iteration >= maxIterations && (finalContent == null || finalContent.isBlank())) {
            finalContent = "Subagent reached max iterations without final response.";
        }

        return new Result(finalContent == null ? "" : finalContent, iteration);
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
