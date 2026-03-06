package com.jclaw.channels;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ChannelAttachmentUtilsTest {

    @Test
    void extensionFromFilenameHandlesMissingAndFallback() {
        assertEquals("png", ChannelAttachmentUtils.extensionFromFilename("image.png", "txt"));
        assertEquals("txt", ChannelAttachmentUtils.extensionFromFilename("noext", "txt"));
        assertEquals("txt", ChannelAttachmentUtils.extensionFromFilename(null, "txt"));
    }

    @Test
    void hasAudioExtensionRecognizesCommonFormats() {
        assertTrue(ChannelAttachmentUtils.hasAudioExtension("clip.OPUS"));
        assertFalse(ChannelAttachmentUtils.hasAudioExtension("document.pdf"));
    }

    @Test
    void appendContentLineAppendsWithNewline() {
        assertEquals("first\nsecond", ChannelAttachmentUtils.appendContentLine("first", "second"));
        assertEquals("only", ChannelAttachmentUtils.appendContentLine("", "only"));
    }

    @Test
    void transcribeAudioCoversUnavailableAndSuccess() {
        AtomicReference<String> failureLabel = new AtomicReference<>("");
        String unavailable = ChannelAttachmentUtils.transcribeAudio(
            null,
            "",
            "voice",
            "%s unavailable",
            "transcribed %s",
            "%s failed",
            (label, ex) -> failureLabel.set(label)
        );
        assertEquals("voice unavailable", unavailable);

        // Fake transcriber that returns text
        var transcriber = new FakeTranscriber();
        String transcript = ChannelAttachmentUtils.transcribeAudio(
            transcriber,
            "local.wav",
            "call",
            "%s unavailable",
            "text: %s",
            "%s failed",
            (label, ex) -> failureLabel.set(label)
        );
        assertEquals("text: hello world", transcript);
        assertEquals("", failureLabel.get());
    }

    private static final class FakeTranscriber extends com.jclaw.voice.GroqTranscriber {
        FakeTranscriber() {
            super("fake");
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public TranscriptionResult transcribe(String localMediaPath) {
            return new TranscriptionResult("hello world", "en", 0.5d);
        }
    }
}
