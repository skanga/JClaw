package com.jclaw.tools;

import com.jclaw.providers.LLMProvider;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.util.ProviderErrors;
import com.jclaw.util.TextUtils;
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
        return run(provider, registry, initialMessages, maxIterations, channel, chatId, deriveSessionKey(channel, chatId), ExecutionContext.none());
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
        return run(provider, registry, initialMessages, maxIterations, channel, chatId, deriveSessionKey(channel, chatId), context);
    }

    static Result run(
        LLMProvider provider,
        ToolRegistry registry,
        List<Message> initialMessages,
        int maxIterations,
        String channel,
        String chatId,
        String sessionKey,
        ExecutionContext context
    ) {
        List<Message> messages = new ArrayList<>(initialMessages);
        String finalContent = "";
        int iteration = 0;
        ExecutionContext requestContext = (context == null ? ExecutionContext.none() : context).ensureRequest();
        com.jclaw.agent.ActiveSkillScope skillScope = null;

        while (iteration < maxIterations) {
            requestContext.throwIfCancelled();
            iteration++;
            if (skillScope != null && skillScope.consumed()) skillScope = null;
            // Subagent loops reuse the same tool-call contract as the main agent loop:
            // keep iterating until the model produces a final answer with no tool calls.
            LLMProvider.LLMResponse response = provider.generate(
                messages,
                registry.getAllTools().stream().toList(),
                requestContext
            );
            if (response == null) {
                throw new ProviderErrors.ProviderCallFailedException("provider returned an empty response");
            }
            if (ProviderErrors.isErrorStopReason(response.stopReason())) {
                throw new ProviderErrors.ProviderCallFailedException(ProviderErrors.normalizeProviderError(response.content()));
            }

            if (response.toolCalls() == null || response.toolCalls().isEmpty()) {
                finalContent = response.content();
                break;
            }

            messages.add(new Message("assistant", response.content(), response.toolCalls(), null));

            for (LLMProvider.ToolCall toolCall : response.toolCalls()) {
                Map<String, Object> arguments =
                    toolCall.arguments() == null ? Map.of() : toolCall.arguments();
                ToolResult result;
                try {
                    result = registry.executeWithContext(
                        toolCall.name(),
                        arguments,
                        channel,
                        chatId,
                        sessionKey,
                        toolCall.id(),
                        skillScope == null || "use_skill".equals(toolCall.name()) ? null : skillScope.capabilities(),
                        skillScope == null || "use_skill".equals(toolCall.name()) ? null : skillScope.skillName(),
                        requestContext
                    );
                    skillScope = com.jclaw.agent.ActiveSkillScope.afterTool(skillScope, toolCall.name(), result);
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

    private static String deriveSessionKey(String channel, String chatId) {
        String effectiveChannel = TextUtils.hasText(channel) ? channel : "cli";
        String effectiveChatId = TextUtils.hasText(chatId) ? chatId : "direct";
        return effectiveChannel + ":" + effectiveChatId;
    }
}
