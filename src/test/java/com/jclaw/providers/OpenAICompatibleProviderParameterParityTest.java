package com.jclaw.providers;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenAICompatibleProviderParameterParityTest {

    @Test
    void kimiK2ForcesTemperatureToOne() throws Exception {
        OpenAiChatRequestParameters parameters = parametersFor("moonshot/kimi-k2.5", 1024, 0.2);
        assertEquals(1.0, parameters.temperature(), 0.00001);
    }

    @Test
    void glmAndO1UseMaxCompletionTokens() throws Exception {
        OpenAiChatRequestParameters glm = parametersFor("glm-4.7", 2048, 0.7);
        assertEquals(2048, glm.maxCompletionTokens());
        assertNull(glm.maxOutputTokens());

        OpenAiChatRequestParameters o1 = parametersFor("o1-mini", 2048, 0.7);
        assertEquals(2048, o1.maxCompletionTokens());
        assertNull(o1.maxOutputTokens());
    }

    @Test
    void regularModelsStillUseMaxTokensAndConfiguredTemperature() throws Exception {
        OpenAiChatRequestParameters parameters = parametersFor("gpt-4o-mini", 4096, 0.3);
        assertEquals(4096, parameters.maxOutputTokens());
        assertNull(parameters.maxCompletionTokens());
        assertEquals(0.3, parameters.temperature(), 0.00001);
    }

    @Test
    void missingApiKeyFailsFast() {
        IllegalArgumentException error = assertThrows(
            IllegalArgumentException.class,
            () -> new OpenAICompatibleProvider(
                "openai",
                null,
                "https://api.openai.com/v1",
                "gpt-4o-mini",
                4096,
                0.3
            )
        );
        assertTrue(error.getMessage().contains("Missing API key for provider 'openai'"));
    }

    private static OpenAiChatRequestParameters parametersFor(
        String modelName,
        int maxTokens,
        double temperature
    ) throws Exception {
        OpenAICompatibleProvider provider = new OpenAICompatibleProvider(
            "openai",
            "test-key",
            "https://api.openai.com/v1",
            modelName,
            maxTokens,
            temperature
        );

        Field modelField = OpenAICompatibleProvider.class.getDeclaredField("model");
        modelField.setAccessible(true);
        ChatModel model = (ChatModel) modelField.get(provider);
        OpenAiChatModel openAi = assertInstanceOf(OpenAiChatModel.class, model);
        return openAi.defaultRequestParameters();
    }
}
