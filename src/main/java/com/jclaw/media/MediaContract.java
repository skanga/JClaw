package com.jclaw.media;

public final class MediaContract {
    public static final long MAX_MEDIA_FILE_BYTES = 50L * 1024 * 1024;

    public static boolean isWithinMediaLimit(long sizeBytes) {
        return sizeBytes < 0 || sizeBytes <= MAX_MEDIA_FILE_BYTES;
    }

    private MediaContract() {
    }
}
