package com.jclaw.voice;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertFalse;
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

        IOException error = org.junit.jupiter.api.Assertions.assertThrows(
            IOException.class,
            () -> transcriber.transcribe("C:/does-not-exist/audio.ogg")
        );
        assertTrue(error.getMessage().contains("not found"));
    }
}
