package com.jclaw.providers;

import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import com.jclaw.tools.ToolResult;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessageType;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnthropicProviderTest {

    @Test
    void generateReturnsToolCallsFromModelResponse() {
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
    void generateReturnsErrorStopReasonWhenModelThrows() {
        ChatModel failingModel = new FailingChatModel("model unavailable");
        AnthropicProvider provider = new AnthropicProvider(failingModel);

        LLMProvider.LLMResponse response = provider.generate(
            List.of(new Message("user", "hello")),
            List.of()
        );

        assertEquals("error", response.stopReason());
        assertTrue(response.content().contains("model unavailable"));
        assertTrue(response.toolCalls().isEmpty());
    }

    @Test
    void generateReturnsErrorWhenCancelledByContext() {
        ChatModel failingModel = new CancellationChatModel("cancelled");
        AnthropicProvider provider = new AnthropicProvider(failingModel);

        LLMProvider.LLMResponse response = provider.generate(
            List.of(new Message("user", "hello")),
            List.of(),
            ExecutionContext.withTimeout(Duration.ofMillis(10))
        );

        assertEquals("error", response.stopReason());
        assertTrue(response.content().toLowerCase().contains("cancel"));
        assertTrue(response.toolCalls().isEmpty());
    }

    @Test
    void storedAssistantToolCallsAndResultsAreConvertedForAnthropic() {
        CapturingChatModel model = new CapturingChatModel(finalTextResponse("Done"));

        AnthropicProvider provider = new AnthropicProvider(model);
        provider.generate(
            List.of(
                new Message("user", "Read README.md"),
                new Message("assistant", "Calling tool", List.of(Map.of(
                    "id", "call_1",
                    "name", "read_file",
                    "arguments", Map.of("path", "README.md")
                )), null),
                new Message("tool", "File content", null, "call_1")
            ),
            List.of(readFileTool())
        );

        ChatRequest request = model.lastRequest();
        assertNotNull(request);
        assertEquals(3, request.messages().size());
        assertEquals(ChatMessageType.AI, request.messages().get(1).type());
        assertEquals(ChatMessageType.TOOL_EXECUTION_RESULT, request.messages().get(2).type());

        AiMessage assistantMessage = assertInstanceOf(AiMessage.class, request.messages().get(1));
        assertEquals("call_1", assistantMessage.toolExecutionRequests().get(0).id());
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

    private static class CancellationChatModel implements ChatModel {
        private final String reason;

        private CancellationChatModel(String reason) {
            this.reason = reason;
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            throw new CancellationException(reason);
        }
    }
}
