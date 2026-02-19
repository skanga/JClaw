package com.jclaw.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.jclaw.util.HttpResponseReader;
import com.jclaw.util.JsonMappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.util.HttpClientSupport;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.net.URI;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

public class WebFetchTool implements Tool {
    private static final String USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final Pattern SCRIPT_PATTERN = Pattern.compile("<script[\\s\\S]*?</script>", Pattern.CASE_INSENSITIVE);
    private static final Pattern STYLE_PATTERN = Pattern.compile("<style[\\s\\S]*?</style>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG_PATTERN = Pattern.compile("<[^>]+>");
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");
    private static final ObjectMapper MAPPER = JsonMappers.json();
    private static final Set<WebFetchTool> ACTIVE_INSTANCES = ConcurrentHashMap.newKeySet();
    private static final Thread NETWORK_EXECUTOR_SHUTDOWN_HOOK = new Thread(
        WebFetchTool::shutdownAllExecutors,
        "jclaw-webfetch-executor-shutdown"
    );
    private static final long EXECUTOR_SHUTDOWN_TIMEOUT_SECONDS = 5L;

    static {
        Runtime.getRuntime().addShutdownHook(NETWORK_EXECUTOR_SHUTDOWN_HOOK);
    }

    private final int maxChars;
    private final OkHttpClient client;
    private final ExecutorService networkExecutor;
    private final AtomicBoolean shutdown = new AtomicBoolean();

    public WebFetchTool(int maxChars) {
        this.maxChars = maxChars > 0 ? maxChars : 50000;
        this.networkExecutor = createNetworkExecutor();
        ACTIVE_INSTANCES.add(this);
        this.client = HttpClientSupport.applyResponseLimits(
            new OkHttpClient.Builder()
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true),
            HttpResponseReader.DEFAULT_MAX_BYTES,
            null,
            null,
            null
        ).build();
    }

    @Override
    public String name() {
        return "web_fetch";
    }

    @Override
    public String description() {
        return "Fetch a URL and extract readable content (HTML to text). Use this to get weather info, news, articles, or any web content.";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "url", Map.of(
                    "type", "string",
                    "description", "URL to fetch"
                ),
                "maxChars", Map.of(
                    "type", "integer",
                    "description", "Maximum characters to extract",
                    "minimum", 100
                )
            ),
            "required", new String[]{"url"}
        );
    }

    @Override
    public ToolResult execute(Map<String, Object> args) {
        return execute(args, ExecutionContext.none());
    }

    @Override
    public ToolResult execute(Map<String, Object> args, ExecutionContext context) {
        ExecutionContext requestContext = context == null ? ExecutionContext.none() : context;
        try {
            requestContext.throwIfCancelled();

            Object urlObj = args.get("url");
            if (urlObj == null) {
                return ToolResult.error("url is required");
            }

            String urlStr = urlObj.toString();

            // Validate URL
            URI uri;
            try {
                uri = URI.create(urlStr);
                String scheme = uri.getScheme();
                if (scheme == null || (!scheme.equals("http") && !scheme.equals("https"))) {
                    return ToolResult.error("only http/https URLs are allowed");
                }
                if (uri.getHost() == null || uri.getHost().isEmpty()) {
                    return ToolResult.error("missing domain in URL");
                }
            } catch (Exception e) {
                return ToolResult.error("invalid URL: " + e.getMessage());
            }

            int maxCharsLimit = this.maxChars;
            Object maxCharsObj = args.get("maxChars");
            if (maxCharsObj != null) {
                try {
                    int mc = ((Number) maxCharsObj).intValue();
                    if (mc > 100) {
                        maxCharsLimit = mc;
                    }
                } catch (Exception ignored) {
                }
            }

            Request request = new Request.Builder()
                .url(urlStr)
                .header("User-Agent", USER_AGENT)
                .build();

            Call call = client.newCall(request);
            try (Response response = executeCall(call, requestContext)) {
                if (!response.isSuccessful()) {
                    String body = HttpResponseReader.readBodyAsString(response.body());
                    return ToolResult.error("request failed: HTTP " + response.code() + " " + body);
                }

                String body = HttpResponseReader.readBodyAsString(response.body());
                String contentType = response.header("Content-Type", "");

                String text;
                String extractor;

                if (contentType.contains("application/json")) {
                    try {
                        JsonNode jsonData = MAPPER.readTree(body);
                        text = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(jsonData);
                        extractor = "json";
                    } catch (Exception e) {
                        text = body;
                        extractor = "raw";
                    }
                } else if (contentType.contains("text/html") ||
                           body.startsWith("<!DOCTYPE") ||
                           body.toLowerCase().startsWith("<html")) {
                    text = extractText(body);
                    extractor = "text";
                } else {
                    text = body;
                    extractor = "raw";
                }

                boolean truncated = text.length() > maxCharsLimit;
                if (truncated) {
                    text = text.substring(0, maxCharsLimit);
                }

                String result = String.format("Fetched %d bytes from %s (extractor: %s, truncated: %s)\n\n%s",
                    text.length(), urlStr, extractor, truncated, text);

                // Return user() so users see fetch results directly (matches Go)
                return ToolResult.user(result);
            }
        } catch (CancellationException e) {
            return ToolResult.error("fetch cancelled: " + (e.getMessage() == null ? "cancelled" : e.getMessage()));
        } catch (Exception e) {
            return ToolResult.error("fetch failed: " + e.getMessage());
        }
    }

    private Response executeCall(Call call, ExecutionContext context) throws Exception {
        var responseFuture = networkExecutor.submit(call::execute);

        while (true) {
            context.throwIfCancelled();
            long remainingMs = context.remainingMillis();
            long waitMs = remainingMs == Long.MAX_VALUE ? 200L : Math.max(1L, Math.min(200L, remainingMs));

            try {
                return responseFuture.get(waitMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
                if (context.isCancelled()) {
                    call.cancel();
                    responseFuture.cancel(true);
                    throw new CancellationException(context.cancellationReason());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                call.cancel();
                responseFuture.cancel(true);
                throw new CancellationException("thread interrupted");
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Exception ex) {
                    throw ex;
                }
                throw new RuntimeException(cause);
            }
        }
    }

    private String extractText(String html) {
        // Remove scripts and styles
        String result = SCRIPT_PATTERN.matcher(html).replaceAll("");
        result = STYLE_PATTERN.matcher(result).replaceAll("");

        // Preserve structural line breaks before removing tags
        result = result.replaceAll("(?i)<\\s*br\\s*/?\\s*>", "\n");
        result = result.replaceAll(
            "(?i)</?(?:p|div|li|h[1-6]|ul|ol|table|tr|td|th|section|article|header|footer|main)>",
            "\n"
        );

        // Remove HTML tags
        result = TAG_PATTERN.matcher(result).replaceAll("");

        // Clean up lines
        String[] lines = result.split("\\R");
        StringBuilder cleaned = new StringBuilder();
        for (String line : lines) {
            line = line.trim();
            line = WHITESPACE_PATTERN.matcher(line).replaceAll(" ");
            if (!line.isEmpty()) {
                cleaned.append(line).append("\n");
            }
        }

        return cleaned.toString().trim();
    }

    @Override
    public void shutdown() {
        shutdownInternal();
    }

    static Thread shutdownHookForTesting() {
        return NETWORK_EXECUTOR_SHUTDOWN_HOOK;
    }

    static Set<WebFetchTool> activeInstancesForTesting() {
        return Set.copyOf(ACTIVE_INSTANCES);
    }

    private void shutdownInternal() {
        if (!shutdown.compareAndSet(false, true)) {
            return;
        }
        ACTIVE_INSTANCES.remove(this);
        networkExecutor.shutdown();
        try {
            if (!networkExecutor.awaitTermination(EXECUTOR_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                networkExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            networkExecutor.shutdownNow();
        }
    }

    private static void shutdownAllExecutors() {
        for (WebFetchTool tool : Set.copyOf(ACTIVE_INSTANCES)) {
            tool.shutdownInternal();
        }
        ACTIVE_INSTANCES.clear();
    }

    private static ExecutorService createNetworkExecutor() {
        AtomicInteger threadCounter = new AtomicInteger(1);
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "jclaw-webfetch-" + threadCounter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        return Executors.newCachedThreadPool(threadFactory);
    }
}
