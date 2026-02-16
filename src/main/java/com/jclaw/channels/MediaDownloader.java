package com.jclaw.channels;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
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

/**
 * Utility for downloading media files from URLs
 */
public class MediaDownloader {
    private static final Logger log = LoggerFactory.getLogger(MediaDownloader.class);
    private static final OkHttpClient HTTP_CLIENT = new OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build();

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

            // Generate unique filename
            String safeExtension = (fileExtension == null || fileExtension.isBlank()) ? "bin" : fileExtension;
            String filename = "media_" + System.currentTimeMillis() + "." + safeExtension;
            Path outputPath = tempDir.resolve(filename);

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

                try (InputStream inputStream = response.body().byteStream();
                     FileOutputStream outputStream = new FileOutputStream(outputPath.toFile())) {

                    byte[] buffer = new byte[8192];
                    int bytesRead;
                    while ((bytesRead = inputStream.read(buffer)) != -1) {
                        outputStream.write(buffer, 0, bytesRead);
                    }
                }

                log.info("Downloaded media to: {}", outputPath);
                return outputPath.toString();
            }

        } catch (IOException e) {
            log.error("Failed to download media", e);
            return null;
        }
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

            Files.list(tempDir)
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

        } catch (IOException e) {
            log.error("Failed to cleanup old media files", e);
        }
    }
}
