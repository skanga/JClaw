package com.jclaw.providers;

import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import com.jclaw.tools.ToolResult;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessageType;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProviderToolCallingTest {

    @Test
    void openAIProviderReturnsToolCallsFromModelResponse() {
        CapturingChatModel model = new CapturingChatModel(toolCallResponse());
        OpenAICompatibleProvider provider = new OpenAICompatibleProvider("openai", model);

        LLMProvider.LLMResponse response = provider.generate(
            List.of(new Message("user", "Read README.md")),
            List.of(readFileTool())
        );

        assertEquals("I will read the file.", response.content());
        assertEquals("tool_calls", response.stopReason());
        assertEquals(1, response.toolCalls().size());
        assertEquals("call_1", response.toolCalls().get(0).id());
        assertEquals("read_file", response.toolCalls().get(0).name());
        assertEquals("README.md", response.toolCalls().get(0).arguments().get("path"));

        assertNotNull(model.lastRequest());
        assertNotNull(model.lastRequest().toolSpecifications());
        assertEquals(1, model.lastRequest().toolSpecifications().size());
        assertEquals("read_file", model.lastRequest().toolSpecifications().get(0).name());
    }

    @Test
    void anthropicProviderReturnsToolCallsFromModelResponse() {
        CapturingChatModel model = new CapturingChatModel(toolCallResponse());
        AnthropicProvider provider = new AnthropicProvider(model);

        LLMProvider.LLMResponse response = provider.generate(
            List.of(new Message("user", "Read README.md")),
            List.of(readFileTool())
        );

        assertEquals("I will read the file.", response.content());
        assertEquals("tool_calls", response.stopReason());
        assertEquals(1, response.toolCalls().size());
        assertEquals("read_file", response.toolCalls().get(0).name());

        assertNotNull(model.lastRequest());
        assertNotNull(model.lastRequest().toolSpecifications());
        assertEquals(1, model.lastRequest().toolSpecifications().size());
    }

    @Test
    void providerConvertsStoredAssistantToolCallsAndToolResults() {
        CapturingChatModel model = new CapturingChatModel(finalTextResponse("Done"));
        OpenAICompatibleProvider provider = new OpenAICompatibleProvider("openai", model);

        Object storedToolCalls = List.of(Map.of(
            "id", "call_1",
            "name", "read_file",
            "arguments", Map.of("path", "README.md")
        ));

        provider.generate(List.of(
            new Message("user", "Read README.md"),
            new Message("assistant", "Calling tool", storedToolCalls, null),
            new Message("tool", "File content", null, "call_1")
        ), List.of(readFileTool()));

        ChatRequest request = model.lastRequest();
        assertNotNull(request);
        assertEquals(3, request.messages().size());
        assertEquals(ChatMessageType.AI, request.messages().get(1).type());
        assertEquals(ChatMessageType.TOOL_EXECUTION_RESULT, request.messages().get(2).type());

        AiMessage assistantMessage = assertInstanceOf(AiMessage.class, request.messages().get(1));
        assertTrue(assistantMessage.hasToolExecutionRequests());
        assertEquals("call_1", assistantMessage.toolExecutionRequests().get(0).id());
        assertEquals("read_file", assistantMessage.toolExecutionRequests().get(0).name());

        ToolExecutionResultMessage toolMessage =
            assertInstanceOf(ToolExecutionResultMessage.class, request.messages().get(2));
        assertEquals("call_1", toolMessage.id());
        assertEquals("read_file", toolMessage.toolName());
        assertEquals("File content", toolMessage.text());
    }

    @Test
    void openAIProviderReturnsErrorStopReasonWhenModelThrows() {
        ChatModel failingModel = new FailingChatModel("upstream timeout");
        OpenAICompatibleProvider provider = new OpenAICompatibleProvider("openai", failingModel);

        LLMProvider.LLMResponse response = provider.generate(
            List.of(new Message("user", "hello")),
            List.of()
        );

        assertEquals("error", response.stopReason());
        assertTrue(response.toolCalls().isEmpty());
        assertTrue(response.content().contains("upstream timeout"));
    }

    @Test
    void anthropicProviderReturnsErrorStopReasonWhenModelThrows() {
        ChatModel failingModel = new FailingChatModel("model unavailable");
        AnthropicProvider provider = new AnthropicProvider(failingModel);

        LLMProvider.LLMResponse response = provider.generate(
            List.of(new Message("user", "hello")),
            List.of()
        );

        assertEquals("error", response.stopReason());
        assertTrue(response.toolCalls().isEmpty());
        assertTrue(response.content().contains("model unavailable"));
    }

    @Test
    void openAIProviderHonorsContextDeadlineCancellation() {
        ChatModel slowModel = new SlowChatModel(10_000);
        OpenAICompatibleProvider provider = new OpenAICompatibleProvider("openai", slowModel);

        LLMProvider.LLMResponse response = provider.generate(
            List.of(new Message("user", "hello")),
            List.of(),
            ExecutionContext.withTimeout(Duration.ofMillis(30))
        );

        assertEquals("error", response.stopReason());
        assertTrue(response.toolCalls().isEmpty());
        assertTrue(response.content().toLowerCase().contains("cancel"));
    }

    @Test
    void openAIProviderRetriesTransientHttpErrors() {
        ScriptedChatModel model = new ScriptedChatModel(
            new HttpException(429, "rate limited"),
            new HttpException(502, "provider unavailable"),
            finalTextResponse("retry worked")
        );
        OpenAICompatibleProvider provider = new OpenAICompatibleProvider("openai", model);

        LLMProvider.LLMResponse response = provider.generate(
            List.of(new Message("user", "hello")),
            List.of()
        );

        assertEquals("retry worked", response.content());
        assertEquals("end_turn", response.stopReason());
        assertEquals(3, model.callCount());
    }

    private static ChatResponse toolCallResponse() {
        ToolExecutionRequest request = ToolExecutionRequest.builder()
            .id("call_1")
            .name("read_file")
            .arguments("{\"path\":\"README.md\"}")
            .build();

        return ChatResponse.builder()
            .aiMessage(AiMessage.from("I will read the file.", List.of(request)))
            .finishReason(FinishReason.TOOL_EXECUTION)
            .build();
    }

    private static ChatResponse finalTextResponse(String content) {
        return ChatResponse.builder()
            .aiMessage(AiMessage.from(content))
            .finishReason(FinishReason.STOP)
            .build();
    }

    private static Tool readFileTool() {
        return new Tool() {
            @Override
            public String name() {
                return "read_file";
            }

            @Override
            public String description() {
                return "Read contents of a file";
            }

            @Override
            public Map<String, Object> parameters() {
                return Map.of(
                    "type", "object",
                    "properties", Map.of(
                        "path", Map.of(
                            "type", "string",
                            "description", "Path to file"
                        )
                    ),
                    "required", new String[]{"path"}
                );
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                return ToolResult.success("ok");
            }
        };
    }

    private static class CapturingChatModel implements ChatModel {
        private final ChatResponse response;
        private ChatRequest lastRequest;

        private CapturingChatModel(ChatResponse response) {
            this.response = response;
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            this.lastRequest = request;
            return response;
        }

        private ChatRequest lastRequest() {
            return lastRequest;
        }
    }

    private static class FailingChatModel implements ChatModel {
        private final String message;

        private FailingChatModel(String message) {
            this.message = message;
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            throw new RuntimeException(message);
        }
    }

    private static class SlowChatModel implements ChatModel {
        private final long sleepMs;

        private SlowChatModel(long sleepMs) {
            this.sleepMs = sleepMs;
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("interrupted");
            }
            return finalTextResponse("late response");
        }
    }

    private static class ScriptedChatModel implements ChatModel {
        private final java.util.List<Object> responses;
        private int callIndex;

        private ScriptedChatModel(Object... responses) {
            this.responses = List.of(responses);
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            if (callIndex < responses.size()) {
                Object response = responses.get(callIndex++);
                if (response instanceof RuntimeException exception) {
                    throw exception;
                }
                if (response instanceof ChatResponse chatResponse) {
                    return chatResponse;
                }
            }
            throw new IllegalStateException("No response configured for call " + (callIndex + 1));
        }

        private int callCount() {
            return callIndex;
        }
    }
}
