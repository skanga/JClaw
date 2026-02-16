package com.jclaw.voice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Groq Whisper transcriber used directly by inbound voice-capable channels.
 */
public class GroqTranscriber {
    private static final String DEFAULT_API_BASE = "https://api.groq.com/openai/v1";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String apiKey;
    private final String apiBase;
    private final OkHttpClient httpClient;

    public GroqTranscriber(String apiKey) {
        this(
            apiKey,
            DEFAULT_API_BASE,
            new OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build()
        );
    }

    GroqTranscriber(String apiKey, String apiBase, OkHttpClient httpClient) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.apiBase = hasText(apiBase) ? apiBase : DEFAULT_API_BASE;
        this.httpClient = httpClient;
    }

    public boolean isAvailable() {
        return hasText(apiKey);
    }

    public TranscriptionResult transcribe(String audioFilePath) throws IOException {
        if (!isAvailable()) {
            throw new IOException("Groq API key is not configured");
        }
        if (!hasText(audioFilePath)) {
            throw new IOException("Audio file path is required");
        }

        File audioFile = new File(audioFilePath);
        if (!audioFile.exists()) {
            throw new IOException("Audio file not found: " + audioFilePath);
        }
        if (!audioFile.canRead()) {
            throw new IOException("Cannot read audio file: " + audioFilePath);
        }

        RequestBody requestBody = new MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", audioFile.getName(),
                RequestBody.create(audioFile, MediaType.parse("audio/*")))
            .addFormDataPart("model", "whisper-large-v3")
            .addFormDataPart("response_format", "json")
            .build();

        String normalizedBase = apiBase.endsWith("/") ? apiBase.substring(0, apiBase.length() - 1) : apiBase;
        Request request = new Request.Builder()
            .url(normalizedBase + "/audio/transcriptions")
            .addHeader("Authorization", "Bearer " + apiKey)
            .post(requestBody)
            .build();

        try (Response response = httpClient.newCall(request).execute()) {
            String responseBody = response.body() != null ? response.body().string() : "";
            if (!response.isSuccessful()) {
                throw new IOException("Groq API error: " + response.code() + " - " + responseBody);
            }

            JsonNode json = MAPPER.readTree(responseBody);
            String text = json.has("text") ? json.get("text").asText("") : "";
            String language = json.has("language") ? json.get("language").asText("") : "";
            Double duration = json.has("duration") ? json.get("duration").asDouble() : null;

            if (!hasText(text)) {
                throw new IOException("Groq transcription response missing text");
            }

            return new TranscriptionResult(text, language, duration);
        }
    }

    public record TranscriptionResult(String text, String language, Double durationSeconds) {
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
