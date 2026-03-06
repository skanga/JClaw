package com.jclaw.channels;

import com.jclaw.media.MediaContract;
import com.jclaw.util.HttpClientSupport;
import com.jclaw.util.OkHttpClients;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Utility for downloading media files from URLs
 */
public class MediaDownloader {
    private static final Logger log = LoggerFactory.getLogger(MediaDownloader.class);
    private static final long MAX_RESPONSE_BYTES = MediaContract.MAX_MEDIA_FILE_BYTES;
    private static final OkHttpClient HTTP_CLIENT = HttpClientSupport.applyResponseLimits(
        OkHttpClients.pooledBuilder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS),
        MAX_RESPONSE_BYTES,
        null,
        null,
        null
    ).build();

    /**
     * Download a file from URL to a temporary location
     *
     * @param url URL to download from
     * @param fileExtension File extension (e.g., "ogg", "mp3")
     * @return Path to downloaded file, or null if download failed
     */
    public static String downloadToTemp(String url, String fileExtension) {
        return downloadToTemp(url, fileExtension, null);
    }

    /**
     * Download a file from URL to a temporary location with optional HTTP headers.
     *
     * @param url URL to download from
     * @param fileExtension File extension (e.g., "ogg", "mp3")
     * @param headers Optional request headers (e.g., Authorization)
     * @return Path to downloaded file, or null if download failed
     */
    public static String downloadToTemp(String url, String fileExtension, Map<String, String> headers) {
        try {
            // Create temp directory for media
            Path tempDir = Paths.get(System.getProperty("java.io.tmpdir"), "jclaw-media");
            Files.createDirectories(tempDir);

            // Download file
            Request.Builder requestBuilder = new Request.Builder()
                .url(url)
                .get();
            if (headers != null) {
                headers.forEach((key, value) -> {
                    if (key != null && !key.isBlank() && value != null && !value.isBlank()) {
                        requestBuilder.addHeader(key, value);
                    }
                });
            }
            Request request = requestBuilder.build();

            try (Response response = HTTP_CLIENT.newCall(request).execute()) {
                if (!response.isSuccessful()) {
                    log.error("Failed to download media: HTTP {}", response.code());
                    return null;
                }

                ResponseBody responseBody = response.body();
                if (responseBody == null) {
                    log.error("Failed to download media: empty response body");
                    return null;
                }

                long contentLength = responseBody.contentLength();
                if (!MediaContract.isWithinMediaLimit(contentLength)) {
                    log.error(
                        "Rejected media download because Content-Length {} exceeds max allowed {} bytes",
                        contentLength,
                        MediaContract.MAX_MEDIA_FILE_BYTES
                    );
                    return null;
                }

                String safeExtension = normalizeExtension(fileExtension);
                Path outputPath = Files.createTempFile(tempDir, "media_", "." + safeExtension);
                boolean downloaded = false;
                try (InputStream inputStream = responseBody.byteStream();
                     FileOutputStream outputStream = new FileOutputStream(outputPath.toFile())) {

                    byte[] buffer = new byte[8192];
                    int bytesRead;
                    long downloadedBytes = 0;
                    while ((bytesRead = inputStream.read(buffer)) != -1) {
                        downloadedBytes += bytesRead;
                        if (!MediaContract.isWithinMediaLimit(downloadedBytes)) {
                            log.error(
                                "Rejected media download because it exceeded max size of {} bytes",
                                MediaContract.MAX_MEDIA_FILE_BYTES
                            );
                            return null;
                        }
                        outputStream.write(buffer, 0, bytesRead);
                    }

                    downloaded = true;
                    log.info("Downloaded media to: {}", outputPath);
                    return outputPath.toString();
                } finally {
                    if (!downloaded) {
                        try {
                            Files.deleteIfExists(outputPath);
                        } catch (IOException e) {
                            log.warn("Failed to delete oversized/partial media file: {}", outputPath, e);
                        }
                    }
                }
            }

        } catch (IOException e) {
            if (isResponseLimitViolation(e)) {
                log.warn("Failed to download media: response exceeds maximum size of {} bytes", MediaContract.MAX_MEDIA_FILE_BYTES);
            } else if (isTransientDownloadFailure(e)) {
                String failure = e.getMessage() == null ? "unknown error" : e.getMessage();
                log.warn("Failed to download media: {}", failure);
            } else {
                log.error("Failed to download media", e);
            }
            return null;
        }
    }

    private static boolean isResponseLimitViolation(IOException e) {
        if (e == null || e.getMessage() == null) {
            return false;
        }
        String message = e.getMessage();
        return message.contains("response body too large")
            || message.contains("response body exceeded limit");
    }

    private static boolean isTransientDownloadFailure(IOException e) {
        if (e == null || e.getMessage() == null) {
            return false;
        }
        String message = e.getMessage().toLowerCase();
        return message.contains("unexpected end of stream")
            || message.contains("stream closed")
            || message.contains("connection reset")
            || message.contains("connection refused")
            || message.contains("connection was aborted")
            || message.contains("timeout");
    }

    private static String normalizeExtension(String fileExtension) {
        if (fileExtension == null || fileExtension.isBlank()) {
            return "bin";
        }

        StringBuilder builder = new StringBuilder(fileExtension.length());
        for (char c : fileExtension.toCharArray()) {
            if (Character.isLetterOrDigit(c)) {
                builder.append(Character.toLowerCase(c));
            }
        }

        if (builder.isEmpty()) {
            return "bin";
        }
        return builder.toString();
    }

    /**
     * Clean up old temporary media files (older than 1 hour)
     */
    public static void cleanupOldFiles() {
        try {
            Path tempDir = Paths.get(System.getProperty("java.io.tmpdir"), "jclaw-media");
            if (!Files.exists(tempDir)) {
                return;
            }

            long cutoffTime = System.currentTimeMillis() - (60 * 60 * 1000); // 1 hour ago

            try (Stream<Path> files = Files.list(tempDir)) {
                files
                .filter(path -> {
                    try {
                        return Files.getLastModifiedTime(path).toMillis() < cutoffTime;
                    } catch (IOException e) {
                        return false;
                    }
                })
                .forEach(path -> {
                    try {
                        Files.delete(path);
                        log.debug("Cleaned up old media file: {}", path);
                    } catch (IOException e) {
                        log.warn("Failed to delete old media file: {}", path, e);
                    }
                });
            }

        } catch (IOException e) {
            log.error("Failed to cleanup old media files", e);
        }
    }
}
