package com.jclaw.tools;

import com.jclaw.providers.LLMProvider;
import com.jclaw.runtime.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class SubagentToolTest {

    @Test
    void testSubagentToolRequiresTask() {
        SubagentTool tool = new SubagentTool((messages, toolList) -> new LLMProvider.LLMResponse("unused", List.of(), "end_turn"), new ToolRegistry());
        ToolResult result = tool.execute(Map.of());

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("task is required"));
    }

    @Test
    void testSubagentToolRequiresProviderAndTools() {
        SubagentTool noProvider = new SubagentTool(null, new ToolRegistry());
        ToolResult noProviderResult = noProvider.execute(Map.of("task", "run"));
        assertTrue(noProviderResult.isError());
        assertTrue(noProviderResult.forLLM().contains("Subagent manager not configured"));

        SubagentTool noTools = new SubagentTool((messages, tools) ->
            new LLMProvider.LLMResponse("unused", List.of(), "end_turn"), null);
        ToolResult noToolsResult = noTools.execute(Map.of("task", "run"));
        assertTrue(noToolsResult.isError());
        assertTrue(noToolsResult.forLLM().contains("Subagent manager not configured"));
    }

    @Test
    void testSubagentToolExecutionUsesMessageToolContext() {
        ToolRegistry tools = new ToolRegistry();
        MessageTool messageTool = new MessageTool();
        tools.register(messageTool);

        AtomicReference<String> calledChannel = new AtomicReference<>();
        AtomicReference<String> calledChatId = new AtomicReference<>();
        AtomicReference<String> calledContent = new AtomicReference<>();

        messageTool.setSendCallback((channel, chatId, content) -> {
            calledChannel.set(channel);
            calledChatId.set(chatId);
            calledContent.set(content);
        });

        AtomicInteger calls = new AtomicInteger();
        LLMProvider provider = (messages, registryTools) -> {
            if (calls.getAndIncrement() == 0) {
                return new LLMProvider.LLMResponse(
                    "delegating to message tool",
                    List.of(new LLMProvider.ToolCall("msg", "message", Map.of("content", "hello"))),
                    "tool_calls"
                );
            }
            return new LLMProvider.LLMResponse("done", List.of(), "end_turn");
        };

        SubagentTool tool = new SubagentTool(provider, tools);
        tool.setContext("telegram", "chat-1");
        ToolResult result = tool.execute(Map.of("task", "send notice", "label", "unit"));

        assertFalse(result.isError());
        assertTrue(result.forLLM().contains("Label: unit"));
        assertEquals("telegram", calledChannel.get());
        assertEquals("chat-1", calledChatId.get());
        assertEquals("hello", calledContent.get());
    }

    @Test
    void testSubagentToolExecutionFallsBackToDefaultContextForMessageDelivery() {
        ToolRegistry tools = new ToolRegistry();
        MessageTool messageTool = new MessageTool();
        AtomicReference<String> calledChannel = new AtomicReference<>();
        AtomicReference<String> calledChatId = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        messageTool.setSendCallback((channel, chatId, content) -> {
            calledChannel.set(channel);
            calledChatId.set(chatId);
        });
        tools.register(messageTool);

        LLMProvider provider = (messages, registryTools) -> {
            if (calls.getAndIncrement() == 0) {
                return new LLMProvider.LLMResponse(
                    "requesting callback",
                    List.of(new LLMProvider.ToolCall("call-id", "message", Map.of("content", "delivered"))),
                    "tool_calls"
                );
            }
            return new LLMProvider.LLMResponse("done", List.of(), "end_turn");
        };

        SubagentTool tool = new SubagentTool(provider, tools);
        tool.setContext("", "");
        ToolResult result = tool.execute(Map.of("task", "fallback context task"));

        assertFalse(result.isError());
        assertEquals(2, calls.get());

        assertEquals("cli", calledChannel.get());
        assertEquals("direct", calledChatId.get());
    }

    @Test
    void testSubagentToolTruncatesLongProviderOutputInUserView() {
        ToolRegistry tools = new ToolRegistry();
        String longContent = "x".repeat(620);
        AtomicInteger calls = new AtomicInteger();

        LLMProvider provider = (messages, registryTools) -> {
            if (calls.getAndIncrement() == 0) {
                return new LLMProvider.LLMResponse(longContent, List.of(), "end_turn");
            }
            return new LLMProvider.LLMResponse("unused", List.of(), "end_turn");
        };

        SubagentTool tool = new SubagentTool(provider, tools);
        ToolResult result = tool.execute(Map.of("task", "long report"));

        assertFalse(result.isError());
        assertEquals(500 + 3, result.forUser().length());
        assertTrue(result.forUser().endsWith("..."));
    }

    @Test
    void testExecuteWithTimeoutContextForwardsCancelledContext() {
        ToolRegistry tools = new ToolRegistry();
        MessageTool messageTool = new MessageTool();
        tools.register(messageTool);
        messageTool.setSendCallback((channel, chatId, content) -> {});

        LLMProvider provider = (messages, registryTools) ->
            new LLMProvider.LLMResponse("done", List.of(), "end_turn");
        SubagentTool tool = new SubagentTool(provider, tools);

        ExecutionContext context = ExecutionContext.cancellable();
        context.cancel("timeout");
        assertThrows(CancellationException.class, () ->
            tool.execute(Map.of("task", "cancelled"), context)
        );
    }
}
