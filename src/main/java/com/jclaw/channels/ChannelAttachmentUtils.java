package com.jclaw.channels;

import java.util.Locale;
import java.util.Set;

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
}

