package com.jclaw.channels;

import com.jclaw.voice.GroqTranscriber;

import java.util.Locale;
import java.util.Set;
import java.util.function.BiConsumer;

public final class ChannelAttachmentUtils {
    private static final Set<String> AUDIO_EXTENSIONS = Set.of(
        "ogg",
        "oga",
        "mp3",
        "wav",
        "m4a",
        "aac",
        "flac",
        "opus",
        "webm"
    );

    private ChannelAttachmentUtils() {}

    public static boolean hasAudioExtension(String filename) {
        String extension = extensionFromFilename(filename, null);
        return extension != null && AUDIO_EXTENSIONS.contains(extension);
    }

    public static String extensionFromFilename(String filename, String fallback) {
        if (filename == null || filename.isBlank()) {
            return fallback;
        }
        int dotIndex = filename.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex >= filename.length() - 1) {
            return fallback;
        }
        String extension = filename.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
        return extension.isBlank() ? fallback : extension;
    }

    public static String appendContentLine(String content, String suffix) {
        String base = content == null ? "" : content;
        if (suffix == null || suffix.isBlank()) {
            return base;
        }
        if (base.isBlank()) {
            return suffix;
        }
        return base + "\n" + suffix;
    }

    public static void appendLine(StringBuilder builder, String line) {
        if (line == null || line.isBlank()) {
            return;
        }
        if (!builder.isEmpty()) {
            builder.append('\n');
        }
        builder.append(line);
    }

    public static String transcribeAudio(
        GroqTranscriber transcriber,
        String localMediaPath,
        String mediaLabel,
        String unavailableTemplate,
        String transcriptionTemplate,
        String failureTemplate,
        BiConsumer<String, Exception> onFailure
    ) {
        String label = mediaLabel == null || mediaLabel.isBlank() ? "audio" : mediaLabel;

        if (localMediaPath == null || localMediaPath.isBlank()) {
            return applyTemplate(unavailableTemplate, label);
        }
        if (transcriber == null || !transcriber.isAvailable()) {
            return applyTemplate(unavailableTemplate, label);
        }

        try {
            GroqTranscriber.TranscriptionResult result = transcriber.transcribe(localMediaPath);
            String text = result.text();
            if (text == null || text.isBlank()) {
                return applyTemplate(unavailableTemplate, label);
            }
            return applyTemplate(transcriptionTemplate, text);
        } catch (Exception e) {
            if (onFailure != null) {
                onFailure.accept(label, e);
            }
            return applyTemplate(failureTemplate, label);
        }
    }

    private static String applyTemplate(String template, String value) {
        if (template == null || template.isBlank()) {
            return "";
        }
        if (template.contains("%s")) {
            return String.format(template, value);
        }
        return template;
    }
}

