package com.jclaw.voice;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroqTranscriberTest {

    @Test
    void testIsAvailableTracksApiKeyPresence() {
        GroqTranscriber missing = new GroqTranscriber("");
        GroqTranscriber present = new GroqTranscriber("test-key");

        assertFalse(missing.isAvailable());
        assertTrue(present.isAvailable());
    }

    @Test
    void testTranscribeFailsWhenFileMissing() {
        GroqTranscriber transcriber = new GroqTranscriber("test-key");

        IOException error = assertThrows(
            IOException.class,
            () -> transcriber.transcribe("C:/does-not-exist/audio.ogg")
        );
        assertTrue(error.getMessage().contains("not found"));
    }

    @Test
    void testTranscribeRejectsEmptyPath() {
        GroqTranscriber transcriber = new GroqTranscriber("test-key");
        IOException error = assertThrows(
            IOException.class,
            () -> transcriber.transcribe("")
        );
        assertTrue(error.getMessage().contains("Audio file path is required"));
    }

    @Test
    void testTranscribeRejectsMissingApiKey() {
        GroqTranscriber transcriber = new GroqTranscriber("");
        IOException error = assertThrows(
            IOException.class,
            () -> transcriber.transcribe("ignored.ogg")
        );
        assertTrue(error.getMessage().contains("not configured"));
    }

    @Test
    void testTranscribeReturnsParsedTextForSuccessResponse() throws Exception {
        AtomicReference<String> seenUrl = new AtomicReference<>();
        OkHttpClient client = new OkHttpClient.Builder()
            .addInterceptor(newResponseInterceptor(
                200,
                """
                    {
                      "text": "hello world",
                      "language": "en",
                      "duration": 2.5
                    }
                    """,
                seenUrl
            ))
            .build();

        Path file = Files.createTempFile("groq", ".ogg");
        Files.writeString(file, "audio", StandardCharsets.UTF_8);
        try {
            GroqTranscriber transcriber = new GroqTranscriber(
                "test-key",
                "https://api.groq.test/",
                client
            );
            GroqTranscriber.TranscriptionResult result = transcriber.transcribe(file.toString());

            assertEquals("hello world", result.text());
            assertEquals("en", result.language());
            assertEquals(2.5, result.durationSeconds(), 0.0001);
            assertEquals("https://api.groq.test/audio/transcriptions", seenUrl.get());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void testTranscribeUsesDefaultApiBaseWhenNullProvided() throws Exception {
        AtomicReference<String> seenUrl = new AtomicReference<>();
        OkHttpClient client = new OkHttpClient.Builder()
            .addInterceptor(newResponseInterceptor(
                200,
                """
                    {
                      "text": "hello world",
                      "language": "en",
                      "duration": 2.5
                    }
                    """,
                seenUrl
            ))
            .build();

        Path file = Files.createTempFile("groq", ".ogg");
        Files.writeString(file, "audio", StandardCharsets.UTF_8);
        try {
            GroqTranscriber transcriber = new GroqTranscriber(
                "test-key",
                null,
                client
            );
            GroqTranscriber.TranscriptionResult result = transcriber.transcribe(file.toString());

            assertEquals("hello world", result.text());
            assertEquals("https://api.groq.com/openai/v1/audio/transcriptions", seenUrl.get());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void testTranscribeRejectsMissingTextInResponse() throws Exception {
        OkHttpClient client = new OkHttpClient.Builder()
            .addInterceptor(newResponseInterceptor(200, "{\"language\":\"en\",\"duration\":1.0}", null))
            .build();

        Path file = Files.createTempFile("groq", ".ogg");
        Files.writeString(file, "audio", StandardCharsets.UTF_8);
        try {
            GroqTranscriber transcriber = new GroqTranscriber("test-key", "https://api.groq.test", client);

            IOException error = assertThrows(
                IOException.class,
                () -> transcriber.transcribe(file.toString())
            );
            assertTrue(error.getMessage().contains("missing text"));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void testTranscribeRejectsUnsuccessfulResponse() throws Exception {
        OkHttpClient client = new OkHttpClient.Builder()
            .addInterceptor(newResponseInterceptor(503, "rate limit", null))
            .build();

        Path file = Files.createTempFile("groq", ".ogg");
        Files.writeString(file, "audio", StandardCharsets.UTF_8);
        try {
            GroqTranscriber transcriber = new GroqTranscriber("test-key", "https://api.groq.test", client);

            IOException error = assertThrows(
                IOException.class,
                () -> transcriber.transcribe(file.toString())
            );
            assertTrue(error.getMessage().contains("Groq API error: 503"));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void testTranscribeRejectsOversizedFile() throws Exception {
        Path file = Files.createTempFile("groq-big", ".ogg");
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "rw")) {
            raf.setLength(50L * 1024L * 1024L + 1L);
        }

        GroqTranscriber transcriber = new GroqTranscriber("test-key");

        IOException error = assertThrows(
            IOException.class,
            () -> transcriber.transcribe(file.toString())
        );
        assertTrue(error.getMessage().contains("exceeds maximum allowed size"));
        Files.deleteIfExists(file);
    }

    private static Interceptor newResponseInterceptor(int code, String body, AtomicReference<String> seenUrl) {
        return chain -> {
            Request request = chain.request();
            if (seenUrl != null) {
                seenUrl.set(request.url().toString());
            }
            return new Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("stub")
                .body(ResponseBody.create(body, MediaType.parse("application/json")))
                .build();
        };
    }
}
