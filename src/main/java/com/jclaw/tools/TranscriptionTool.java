package com.jclaw.tools;

import com.jclaw.media.MediaContract;
import com.jclaw.util.HttpResponseReader;
import com.jclaw.runtime.ExecutionContext;
import okhttp3.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.jclaw.util.JsonMappers;
import com.jclaw.util.HttpClientSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Tool for transcribing audio files using Groq's Whisper API
 */
public class TranscriptionTool implements Tool {
    private static final Logger log = LoggerFactory.getLogger(TranscriptionTool.class);
    private static final String GROQ_API_URL = "https://api.groq.com/openai/v1/audio/transcriptions";
    private static final ObjectMapper MAPPER = JsonMappers.json();
    private static final Set<TranscriptionTool> ACTIVE_INSTANCES = ConcurrentHashMap.newKeySet();
    private static final Thread NETWORK_EXECUTOR_SHUTDOWN_HOOK = new Thread(
        TranscriptionTool::shutdownAllExecutors,
        "jclaw-transcription-executor-shutdown"
    );
    private static final long EXECUTOR_SHUTDOWN_TIMEOUT_SECONDS = 5L;

    static {
        Runtime.getRuntime().addShutdownHook(NETWORK_EXECUTOR_SHUTDOWN_HOOK);
    }

    private final String apiKey;
    private final Path workspace;
    private final boolean restrictToWorkspace;
    private final OkHttpClient httpClient;
    private final ExecutorService networkExecutor;
    private final AtomicBoolean shutdown = new AtomicBoolean();

    public TranscriptionTool(String apiKey) {
        this(apiKey, System.getProperty("user.dir"), true);
    }

    public TranscriptionTool(String apiKey, String workspace) {
        this(apiKey, workspace, true);
    }

    public TranscriptionTool(String apiKey, String workspace, boolean restrictToWorkspace) {
        this.apiKey = apiKey;
        this.workspace = Path.of(workspace).toAbsolutePath().normalize();
        this.restrictToWorkspace = restrictToWorkspace;
        this.networkExecutor = createNetworkExecutor();
        ACTIVE_INSTANCES.add(this);
        this.httpClient = HttpClientSupport.applyResponseLimits(
            new OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(120, TimeUnit.SECONDS),
            HttpResponseReader.DEFAULT_MAX_BYTES,
            null,
            null,
            null
        ).build();
    }

    @Override
    public String name() {
        return "transcribe_audio";
    }

    @Override
    public String description() {
        return "Transcribe audio files to text using Groq's Whisper model. " +
               "Supports various audio formats (mp3, wav, m4a, ogg, etc.)";
    }

    @Override
    public Map<String, Object> parameters() {
        return Map.of(
            "type", "object",
            "properties", Map.of(
                "file_path", Map.of(
                    "type", "string",
                    "description", "Path to the audio file to transcribe, relative to workspace"
                ),
                "language", Map.of(
                    "type", "string",
                    "description", "Optional language code (e.g., 'en', 'es', 'fr'). Auto-detected if not specified."
                ),
                "prompt", Map.of(
                    "type", "string",
                    "description", "Optional prompt to guide transcription (e.g., specific terminology)"
                )
            ),
            "required", new String[]{"file_path"}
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

            // Parse arguments
            Object filePathObj = args.get("file_path");
            if (filePathObj == null) {
                return ToolResult.error("file_path is required");
            }
            String filePath = filePathObj.toString();
            String language = args.containsKey("language") ? args.get("language").toString() : null;
            String prompt = args.containsKey("prompt") ? args.get("prompt").toString() : null;

            // Validate file
            Path audioPath = resolvePath(filePath);
            if (restrictToWorkspace && !audioPath.startsWith(workspace)) {
                return ToolResult.error("Path is outside working directory");
            }

            File audioFile = audioPath.toFile();
            if (!audioFile.exists()) {
                return ToolResult.error("Audio file not found: " + filePath);
            }

            if (!audioFile.canRead()) {
                return ToolResult.error("Cannot read audio file: " + filePath);
            }
            if (!MediaContract.isWithinMediaLimit(audioFile.length())) {
                return ToolResult.error("Audio file exceeds maximum allowed size of "
                    + MediaContract.MAX_MEDIA_FILE_BYTES + " bytes");
            }

            // Transcribe
            String transcription = transcribeAudio(audioFile, language, prompt, requestContext);

            return ToolResult.success(transcription);

        } catch (CancellationException e) {
            return ToolResult.error("Transcription cancelled: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            return ToolResult.error(e.getMessage());
        } catch (Exception e) {
            log.error("Transcription failed", e);
            return ToolResult.error("Transcription failed: " + e.getMessage());
        }
    }

    private Path resolvePath(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            throw new IllegalArgumentException("file_path is required");
        }

        Path path = Path.of(filePath);
        if (path.isAbsolute()) {
            throw new IllegalArgumentException("absolute paths are not allowed");
        }

        return workspace.resolve(path).toAbsolutePath().normalize();
    }

    /**
     * Transcribe audio file using Groq API
     */
    private String transcribeAudio(
        File audioFile,
        String language,
        String prompt,
        ExecutionContext context
    ) throws Exception {
        // Build multipart request
        MultipartBody.Builder bodyBuilder = new MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", audioFile.getName(),
                RequestBody.create(audioFile, MediaType.parse("audio/*")))
            .addFormDataPart("model", "whisper-large-v3");

        if (language != null) {
            bodyBuilder.addFormDataPart("language", language);
        }

        if (prompt != null) {
            bodyBuilder.addFormDataPart("prompt", prompt);
        }

        RequestBody requestBody = bodyBuilder.build();

        // Build request
        Request request = new Request.Builder()
            .url(GROQ_API_URL)
            .addHeader("Authorization", "Bearer " + apiKey)
            .post(requestBody)
            .build();

        // Execute request with cooperative cancellation.
        Call call = httpClient.newCall(request);
        try (Response response = executeCall(call, context)) {
            if (!response.isSuccessful()) {
                String errorBody = HttpResponseReader.readBodyAsString(response.body());
                throw new IOException("Groq API error: " + response.code() + " - " + errorBody);
            }

            String responseBody = HttpResponseReader.readBodyAsString(response.body());
            JsonNode jsonResponse = MAPPER.readTree(responseBody);

            // Extract transcription text
            if (jsonResponse.has("text")) {
                return jsonResponse.get("text").asText();
            } else {
                throw new IOException("Unexpected response format: " + responseBody);
            }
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

    @Override
    public void shutdown() {
        shutdownInternal();
    }

    static Thread shutdownHookForTesting() {
        return NETWORK_EXECUTOR_SHUTDOWN_HOOK;
    }

    static Set<TranscriptionTool> activeInstancesForTesting() {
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
        for (TranscriptionTool tool : Set.copyOf(ACTIVE_INSTANCES)) {
            tool.shutdownInternal();
        }
        ACTIVE_INSTANCES.clear();
    }

    private static ExecutorService createNetworkExecutor() {
        AtomicInteger threadCounter = new AtomicInteger(1);
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "jclaw-transcription-" + threadCounter.getAndIncrement());
            thread.setDaemon(true);
            return thread;
        };
        return Executors.newCachedThreadPool(threadFactory);
    }
}
