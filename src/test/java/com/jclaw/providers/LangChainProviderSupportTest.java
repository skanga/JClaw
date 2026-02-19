package com.jclaw.providers;

import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import com.jclaw.tools.ToolResult;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageType;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ToolChoice;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonBooleanSchema;
import dev.langchain4j.model.chat.request.json.JsonEnumSchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonNumberSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LangChainProviderSupportTest {
    @Test
    void registersProviderCallExecutorShutdownHook() throws Exception {
        Thread shutdownHook = extractShutdownHook();
        assertEquals("jclaw-langchain-provider-executor-shutdown", shutdownHook.getName());
        assertNotNull(ExecutorService.class.cast(extractCallExecutor()));
        assertTrue(Runtime.getRuntime().removeShutdownHook(shutdownHook), "shutdown hook should be registered");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
    }


    @Test
    void generateBuildsToolSpecsWhenToolsAreProvided() {
        CapturingChatModel model = new CapturingChatModel(toolCallResponse());

        LLMProvider.LLMResponse response = LangChainProviderSupport.generate(
            model,
            List.of(new Message("user", "Read README.md")),
            List.of(sampleTool()),
            ExecutionContext.none()
        );

        assertEquals("Done", response.content());
        assertEquals("end_turn", response.stopReason());
        assertNotNull(response.usage());
        assertEquals(0, response.toolCalls().size());

        ChatRequest request = model.lastRequest();
        assertNotNull(request);
        assertEquals(ToolChoice.AUTO, request.toolChoice());
        assertNotNull(request.toolSpecifications());
        assertEquals(1, request.toolSpecifications().size());
    }

    @Test
    void generateSkipsToolSpecsWhenToolsAreMissing() {
        CapturingChatModel model = new CapturingChatModel(finalTextResponse());

        LLMProvider.LLMResponse response = LangChainProviderSupport.generate(
            model,
            List.of(new Message("user", "Hello")),
            null,
            ExecutionContext.none()
        );

        assertEquals("Hello back", response.content());
        assertEquals("end_turn", response.stopReason());
        assertEquals(0, response.toolCalls().size());

        ChatRequest request = model.lastRequest();
        assertNotNull(request);
        assertEquals(List.of(), request.toolSpecifications());
    }

    @Test
    void generateWithTimeoutThrowsCancellation() {
        SlowChatModel model = new SlowChatModel(Duration.ofMillis(300));

        assertThrows(CancellationException.class, () -> LangChainProviderSupport.generate(
            model,
            List.of(new Message("user", "timeout")),
            List.of(),
            ExecutionContext.withTimeout(Duration.ofMillis(10))
        ));
    }

    @Test
    void toProviderResponseHandlesNullResponse() throws Exception {
        LLMProvider.LLMResponse response = invokePrivate("toProviderResponse", new Class<?>[]{ChatResponse.class}, (Object) null);

        assertEquals("", response.content());
        assertTrue(response.toolCalls().isEmpty());
        assertEquals("end_turn", response.stopReason());
        assertNull(response.usage());
    }

    @Test
    void toUsageInfoHandlesNullAndFallbackTokens() throws Exception {
        TokenUsage missingTotal = mockTokenUsage(3, 4, null);
        LLMProvider.UsageInfo usage = invokePrivate(
            "toUsageInfo",
            new Class<?>[]{TokenUsage.class},
            missingTotal
        );

        assertEquals(3, usage.promptTokens());
        assertEquals(4, usage.completionTokens());
        assertEquals(7, usage.totalTokens());
        assertNull(invokePrivate("toUsageInfo", new Class<?>[]{TokenUsage.class}, (Object) null));
    }

    @Test
    void toStopReasonCoversBranches() throws Exception {
        assertEquals("tool_calls", invokePrivate(
            "toStopReason",
            new Class<?>[]{FinishReason.class, List.class},
            null,
            List.of(new LLMProvider.ToolCall("call", "tool", Map.of()))
        ));
        assertEquals("end_turn", invokePrivate(
            "toStopReason",
            new Class<?>[]{FinishReason.class, List.class},
            null,
            List.of()
        ));
        assertEquals("max_tokens", invokePrivate(
            "toStopReason",
            new Class<?>[]{FinishReason.class, List.class},
            FinishReason.LENGTH,
            List.of()
        ));
        assertEquals("tool_calls", invokePrivate(
            "toStopReason",
            new Class<?>[]{FinishReason.class, List.class},
            FinishReason.TOOL_EXECUTION,
            List.of()
        ));
        assertEquals("content_filter", invokePrivate(
            "toStopReason",
            new Class<?>[]{FinishReason.class, List.class},
            FinishReason.CONTENT_FILTER,
            List.of()
        ));
        assertEquals("other", invokePrivate(
            "toStopReason",
            new Class<?>[]{FinishReason.class, List.class},
            FinishReason.OTHER,
            List.of()
        ));
    }

    @Test
    void toProviderToolCallsHandlesNullAndMalformedArguments() throws Exception {
        List<LLMProvider.ToolCall> emptyToolCalls = invokePrivate(
            "toProviderToolCalls",
            new Class<?>[]{AiMessage.class},
            (Object) null
        );
        assertTrue(emptyToolCalls.isEmpty());

        AiMessage toolMessage = AiMessage.from(
            "tool response",
            List.of(
                ToolExecutionRequest.builder().id("call_1").name("ok").arguments("{\"x\":1}").build(),
                ToolExecutionRequest.builder().id("call_2").name("bad").arguments("{\"x\":}").build()
            )
        );

        List<LLMProvider.ToolCall> parsed = invokePrivate(
            "toProviderToolCalls",
            new Class<?>[]{AiMessage.class},
            toolMessage
        );
        assertEquals(2, parsed.size());
        assertEquals(1, parsed.getFirst().arguments().get("x"));
        assertEquals(Map.of("_raw", "{\"x\":}"), parsed.get(1).arguments());
    }

    @Test
    void toChatMessagesCoversAssistantToolCallsAndFallbackBranches() throws Exception {
        Message assistantWithToolCall = new Message("assistant", "Calling", List.of(Map.of(
            "id", "call-id",
            "name", "read_file",
            "arguments", Map.of("path", "README.md")
        )), null);

        Message toolResultKnown = new Message("tool", "Tool content", null, "call-id");
        Message toolResultUnknown = new Message("tool", "Unknown", null, null);
        Message plainUser = new Message("user", "plain user");
        Message plainSystem = new Message("system", "System prompt");
        Message weird = new Message("other", "fallback");
        Message storedToolCallObject = new Message("assistant", "No tools", new LLMProvider.ToolCall("id", "x", Map.of()), null);

        List<ChatMessage> chatMessages = invokePrivate(
            "toChatMessages",
            new Class<?>[]{List.class},
            List.of(
                assistantWithToolCall,
                toolResultKnown,
                toolResultUnknown,
                plainUser,
                plainSystem,
                weird,
                storedToolCallObject
            )
        );

        assertEquals(ChatMessageType.AI, chatMessages.getFirst().type());
        AiMessage ai = (AiMessage) chatMessages.getFirst();
        assertEquals(1, ai.toolExecutionRequests().size());
        assertEquals("call-id", ai.toolExecutionRequests().getFirst().id());
        assertEquals("read_file", ai.toolExecutionRequests().getFirst().name());
        assertEquals(ChatMessageType.TOOL_EXECUTION_RESULT, chatMessages.get(1).type());
        assertEquals("call-id", ((ToolExecutionResultMessage) chatMessages.get(1)).id());
        assertEquals("tool", ((ToolExecutionResultMessage) chatMessages.get(2)).toolName());
        assertEquals(ChatMessageType.USER, chatMessages.get(3).type());
        assertEquals(ChatMessageType.SYSTEM, chatMessages.get(4).type());
        assertEquals(ChatMessageType.USER, chatMessages.get(5).type());
        assertEquals(ChatMessageType.AI, chatMessages.get(6).type());
    }

    @Test
    void extractStoredToolCallsAndSingleFallbackBehavior() throws Exception {
        List<LLMProvider.ToolCall> fromList = invokePrivate(
            "extractStoredToolCalls",
            new Class<?>[]{Object.class},
            List.of(
                new LLMProvider.ToolCall("from", "tool", Map.of()),
                Map.of("id", "from-map", "name", "tool", "arguments", Map.of("x", 1)),
                123
            )
        );
        assertEquals(2, fromList.size());

        List<LLMProvider.ToolCall> fallbackCalls = invokePrivate(
            "extractStoredToolCalls",
            new Class<?>[]{Object.class},
            123
        );
        assertEquals(0, fallbackCalls.size());
    }

    @Test
    void schemaAndArgumentHelpersCoverBranching() throws Exception {
        assertNotNull(invokePrivate(
            "toToolSpecifications",
            new Class<?>[]{List.class},
            Arrays.asList(null, sampleTool())
        ));
        assertNotNull(invokePrivate(
            "toObjectSchema",
            new Class<?>[]{Map.class},
            Map.of()
        ));
        assertEquals("object", invokePrivate(
            "normalizedType",
            new Class<?>[]{Map.class, List.class},
            Map.of("properties", Map.of("x", Map.of("type", "string"))),
            List.of()
        ));
        assertEquals("array", invokePrivate(
            "normalizedType",
            new Class<?>[]{Map.class, List.class},
            Map.of("items", List.of("x")),
            List.of()
        ));
        assertEquals("string", invokePrivate(
            "normalizedType",
            new Class<?>[]{Map.class, List.class},
            Map.of(),
            List.of()
        ));

        assertInstanceOf(JsonObjectSchema.class, invokePrivate(
            "toJsonSchemaElement",
            new Class<?>[]{Object.class},
            mapOf("type", "object", "properties", Map.of("path", Map.of("type", "string")))
        ));
        assertInstanceOf(JsonArraySchema.class, invokePrivate(
            "toJsonSchemaElement",
            new Class<?>[]{Object.class},
            mapOf("type", "array", "items", mapOf("type", "string"))
        ));
        assertInstanceOf(JsonIntegerSchema.class, invokePrivate(
            "toJsonSchemaElement",
            new Class<?>[]{Object.class},
            mapOf("type", "integer")
        ));
        assertInstanceOf(JsonNumberSchema.class, invokePrivate(
            "toJsonSchemaElement",
            new Class<?>[]{Object.class},
            mapOf("type", "number")
        ));
        assertInstanceOf(JsonBooleanSchema.class, invokePrivate(
            "toJsonSchemaElement",
            new Class<?>[]{Object.class},
            mapOf("type", "boolean")
        ));
        assertInstanceOf(JsonEnumSchema.class, invokePrivate(
            "toJsonSchemaElement",
            new Class<?>[]{Object.class},
            mapOf("enum", List.of("a", "b"))
        ));
        assertInstanceOf(JsonStringSchema.class, invokePrivate(
            "toJsonSchemaElement",
            new Class<?>[]{Object.class},
            Map.of("type", "string")
        ));
    }

    @Test
    void parseAndRenderArgumentHelpersHandleAllShapesAndFailures() throws Exception {
        assertEquals(Map.of(), invokePrivate(
            "parseArgumentsJson",
            new Class<?>[]{String.class},
            " "
        ));
        assertEquals(Map.of("_raw", "{bad-json"), invokePrivate(
            "parseArgumentsJson",
            new Class<?>[]{String.class},
            "{bad-json"
        ));
        assertEquals(Map.of("x", 1), invokePrivate(
            "parseArgumentsJson",
            new Class<?>[]{String.class},
            "{\"x\":1}"
        ));

        assertEquals(Map.of(), invokePrivate(
            "toArgumentsMap",
            new Class<?>[]{Object.class},
            (Object) null
        ));
        assertEquals(Map.of("x", 1), invokePrivate(
            "toArgumentsMap",
            new Class<?>[]{Object.class},
            Map.of("x", 1)
        ));
        assertEquals(Map.of("x", 1), invokePrivate(
            "toArgumentsMap",
            new Class<?>[]{Object.class},
            "{\"x\":1}"
        ));
        assertEquals(Map.of("value", 5), invokePrivate(
            "toArgumentsMap",
            new Class<?>[]{Object.class},
            5
        ));

        assertEquals("{}", invokePrivate("argumentsToJson", new Class<?>[]{Map.class}, (Object) null));
        assertEquals("{}", invokePrivate("argumentsToJson", new Class<?>[]{Map.class}, Map.of()));
        assertEquals("{\"x\":1}", invokePrivate("argumentsToJson", new Class<?>[]{Map.class}, Map.of("x", 1)));
        Map<String, Object> recursive = new LinkedHashMap<>();
        Map<String, Object> recursiveChild = new LinkedHashMap<>();
        recursive.put("self", recursiveChild);
        recursiveChild.put("self", recursive);
        assertEquals("{}", invokePrivate("argumentsToJson", new Class<?>[]{Map.class}, recursive));

        assertEquals("call_1", invokePrivate(
            "ensureCallId",
            new Class<?>[]{String.class, AtomicInteger.class},
            null,
            new AtomicInteger(1)
        ));
        assertEquals("explicit", invokePrivate(
            "ensureCallId",
            new Class<?>[]{String.class, AtomicInteger.class},
            "explicit",
            new AtomicInteger(1)
        ));
        assertEquals("", invokePrivate("contentOrEmpty", new Class<?>[]{String.class}, (Object) null));
        assertEquals("x", invokePrivate("contentOrEmpty", new Class<?>[]{String.class}, "x"));

        assertEquals(List.of(), invokePrivate("toStringList", new Class<?>[]{Object.class}, (Object) null));
        assertEquals(List.of("a", "b"), invokePrivate("toStringList", new Class<?>[]{Object.class}, (Object) new String[]{"", "a", "b"}));
        assertEquals(List.of("a", "b"), invokePrivate("toStringList", new Class<?>[]{Object.class}, Arrays.asList("a", "", "b")));
        assertEquals(List.of("7"), invokePrivate("toStringList", new Class<?>[]{Object.class}, 7));

        Map<String, Object> keyed = invokePrivate(
            "toStringKeyMap",
            new Class<?>[]{Map.class},
            mapOf("", "x", "kept", 1, 2, 3)
        );
        assertEquals(2, keyed.size());
        assertEquals(1, keyed.get("kept"));
        assertEquals(3, keyed.get("2"));
    }

    @SuppressWarnings("unchecked")
    private static <T> T invokePrivate(String methodName, Class<?>[] paramTypes, Object... args) throws Exception {
        Method method = LangChainProviderSupport.class.getDeclaredMethod(methodName, paramTypes);
        method.setAccessible(true);
        return (T) method.invoke(null, args);
    }

    private static ChatResponse toolCallResponse() {
        return ChatResponse.builder()
            .aiMessage(AiMessage.from("Done"))
            .tokenUsage(mockTokenUsage(1, 2, 3))
            .finishReason(FinishReason.STOP)
            .build();
    }

    private static ChatResponse finalTextResponse() {
        return ChatResponse.builder()
            .aiMessage(AiMessage.from("Hello back"))
            .tokenUsage(mockTokenUsage(1, 2, 3))
            .finishReason(FinishReason.STOP)
            .build();
    }

    private static TokenUsage mockTokenUsage(int input, int output, Integer total) {
        TokenUsage usage = mock(TokenUsage.class);
        when(usage.inputTokenCount()).thenReturn(input);
        when(usage.outputTokenCount()).thenReturn(output);
        when(usage.totalTokenCount()).thenReturn(total);
        return usage;
    }

    private static Tool sampleTool() {
        return new Tool() {
            @Override
            public String name() {
                return "read_file";
            }

            @Override
            public String description() {
                return "Read file";
            }

            @Override
            public Map<String, Object> parameters() {
                return mapOf(
                    "type", "object",
                    "properties", mapOf("path", mapOf("type", "string")),
                    "required", new String[] {"path"},
                    "additionalProperties", false
                );
            }

            @Override
            public ToolResult execute(Map<String, Object> args) {
                return ToolResult.success("ok");
            }
        };
    }

    private static Map<String, Object> mapOf(Object... items) {
        if (items.length % 2 != 0) {
            throw new IllegalArgumentException("Expected even number of values");
        }
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < items.length; i += 2) {
            values.put(String.valueOf(items[i]), items[i + 1]);
        }
        return values;
    }

    private static Thread extractShutdownHook() throws Exception {
        var hookField = LangChainProviderSupport.class.getDeclaredField("PROVIDER_CALL_EXECUTOR_SHUTDOWN_HOOK");
        hookField.setAccessible(true);
        return (Thread) hookField.get(null);
    }

    private static ExecutorService extractCallExecutor() throws Exception {
        var executorField = LangChainProviderSupport.class.getDeclaredField("PROVIDER_CALL_EXECUTOR");
        executorField.setAccessible(true);
        return (ExecutorService) executorField.get(null);
    }

    private static class CapturingChatModel implements ChatModel {
        private final ChatResponse response;
        private ChatRequest lastRequest;

        private CapturingChatModel(ChatResponse response) {
            this.response = response;
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            lastRequest = request;
            return response;
        }

        private ChatRequest lastRequest() {
            return lastRequest;
        }
    }

    private record SlowChatModel(Duration sleep) implements ChatModel {

        @Override
            public ChatResponse chat(ChatRequest request) {
                try {
                    Thread.sleep(sleep.toMillis());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return finalTextResponse();
            }
        }
}
