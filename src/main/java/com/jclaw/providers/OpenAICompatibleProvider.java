package com.jclaw.providers;

import com.jclaw.runtime.ExecutionContext;
import com.jclaw.session.Message;
import com.jclaw.tools.Tool;
import com.jclaw.providers.backends.langchain.OkHttpLangChainClientBuilder;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.RetriableException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import static com.jclaw.util.TextUtils.hasText;

public class OpenAICompatibleProvider implements LLMProvider {
    private static final Logger log = LoggerFactory.getLogger(OpenAICompatibleProvider.class);
    private final ChatModel model;
    private final String provider;
    private static final int MAX_CHAT_ATTEMPTS = 3;
    private static final long INITIAL_RETRY_DELAY_MS = 250L;
    private static final long MAX_RETRY_DELAY_MS = 2_000L;
    private static final Set<Integer> RETRYABLE_HTTP_STATUSES = Set.of(429, 502, 503);
    private static final String FALLBACK_API_BASE = "https://api.openai.com/v1";
    private static final String MISSING_API_KEY_MESSAGE = "Missing API key for provider '%s'. Configure providers.%s.api_key, or use the configured auth_method flow.";

    public OpenAICompatibleProvider(
        String provider,
        String apiKey,
        String apiBase,
        String modelName,
        int maxTokens,
        double temperature
    ) {
        this(provider, apiKey, apiBase, modelName, maxTokens, temperature, null);
    }

    public OpenAICompatibleProvider(
        String provider,
        String apiKey,
        String apiBase,
        String modelName,
        int maxTokens,
        double temperature,
        String proxy
    ) {
        if (!hasText(apiKey)) {
            String normalizedProvider = hasText(provider) ? provider : "<unknown>";
            throw new IllegalArgumentException(MISSING_API_KEY_MESSAGE.formatted(normalizedProvider, normalizedProvider));
        }
        this.provider = provider;
        OpenAiChatModel.OpenAiChatModelBuilder builder = OpenAiChatModel.builder()
            .apiKey(apiKey)
            .baseUrl(hasText(apiBase) ? apiBase : FALLBACK_API_BASE)
            .modelName(modelName)
            .temperature(resolveTemperature(modelName, temperature));

        ProviderProxy.ProxyConfig proxyConfig = ProviderProxy.parse(proxy);
        OkHttpLangChainClientBuilder httpClientBuilder = new OkHttpLangChainClientBuilder();
        if (proxyConfig != null) {
            httpClientBuilder.proxy(proxyConfig.toJavaNetProxy());
        }
        builder.httpClientBuilder(httpClientBuilder);

        if (usesMaxCompletionTokens(modelName)) {
            // Modern responses for some providers require max_completion_tokens,
            // older ones reject that field and prefer max_tokens.
            builder.maxCompletionTokens(maxTokens);
        } else {
            builder.maxTokens(maxTokens);
        }

        this.model = builder.build();
    }

    OpenAICompatibleProvider(String provider, ChatModel model) {
        this.provider = provider;
        this.model = model;
    }

    @Override
    public LLMResponse generate(List<Message> messages, List<Tool> tools) {
        return generate(messages, tools, ExecutionContext.none());
    }

    @Override
    public LLMResponse generate(List<Message> messages, List<Tool> tools, ExecutionContext context) {
        ExecutionContext effectiveContext = context == null ? ExecutionContext.none() : context;
        for (int attempt = 1; attempt <= MAX_CHAT_ATTEMPTS; attempt++) {
            effectiveContext.throwIfCancelled();
            try {
                return LangChainProviderSupport.generate(model, messages, tools, effectiveContext);
            } catch (CancellationException e) {
                String detail = e.getMessage() != null && !e.getMessage().isBlank()
                    ? e.getMessage()
                    : "request cancelled";
                log.warn("OpenAI-compatible provider call cancelled: {}", detail);
                return new LLMResponse("Error: request cancelled: " + detail, List.of(), "error");
            } catch (Exception e) {
                if (isRetryableTransientFailure(e) && attempt < MAX_CHAT_ATTEMPTS && !effectiveContext.isCancelled()) {
                    long retryDelayMs = resolveRetryDelay(attempt);
                    log.warn(
                        "Retryable OpenAI-compatible provider failure (attempt {}/{}): {}",
                        attempt,
                        MAX_CHAT_ATTEMPTS,
                        safeFailureMessage(e)
                    );
                    try {
                        sleepBeforeRetry(effectiveContext, retryDelayMs);
                    } catch (CancellationException cancelled) {
                        String detail = cancelled.getMessage() != null && !cancelled.getMessage().isBlank()
                            ? cancelled.getMessage()
                            : "request cancelled";
                        log.warn("OpenAI-compatible provider call cancelled: {}", detail);
                        return new LLMResponse("Error: request cancelled: " + detail, List.of(), "error");
                    }
                    continue;
                }
                String detail = safeFailureMessage(e);
                log.error("Failed to generate response using {} provider: {}", provider, detail);
                log.debug("Provider failure details for {}", provider, e);
                return new LLMResponse("Error: " + detail, List.of(), "error");
            }
        }
        return new LLMResponse("Error: request failed after retries", List.of(), "error");
    }

    private static long resolveRetryDelay(int attempt) {
        long delayMs = INITIAL_RETRY_DELAY_MS * (1L << Math.max(0, attempt - 1));
        return Math.min(delayMs, MAX_RETRY_DELAY_MS);
    }

    private static void sleepBeforeRetry(ExecutionContext context, long delayMs) {
        if (delayMs <= 0) {
            return;
        }
        context.throwIfCancelled();
        long remainingMs = context.remainingMillis();
        long safeDelayMs = remainingMs == Long.MAX_VALUE ? delayMs : Math.min(delayMs, remainingMs);
        if (safeDelayMs <= 0) {
            context.throwIfCancelled();
            throw new CancellationException("execution context timed out");
        }

        try {
            Thread.sleep(safeDelayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("thread interrupted");
        }
        context.throwIfCancelled();
    }

    private static boolean isRetryableTransientFailure(Throwable e) {
        Throwable current = e;
        while (current != null) {
            if (current instanceof RetriableException) {
                return true;
            }
            if (current instanceof HttpException httpException && RETRYABLE_HTTP_STATUSES.contains(httpException.statusCode())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static String safeFailureMessage(Throwable e) {
        if (e == null) {
            return "error";
        }
        return e.getMessage() != null && !e.getMessage().isBlank()
            ? e.getMessage()
            : e.getClass().getSimpleName();
    }

    private static boolean usesMaxCompletionTokens(String modelName) {
        String lowerModel = normalizeModelName(modelName);
        // API compatibility matrix: some backends only accept max_completion_tokens.
        return lowerModel.contains("glm") || lowerModel.contains("o1");
    }

    private static double resolveTemperature(String modelName, double configuredTemperature) {
        String lowerModel = normalizeModelName(modelName);
        // Some models enforce fixed temperature semantics; force the expected value.
        if (lowerModel.contains("kimi") && lowerModel.contains("k2")) {
            return 1.0;
        }
        return configuredTemperature;
    }

    private static String normalizeModelName(String modelName) {
        return modelName == null ? "" : modelName.toLowerCase(Locale.ROOT);
    }
}

