package com.jclaw.channels;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.jclaw.media.MediaContract;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MediaDownloaderTest {

    @Test
    void testDownloadToTempWritesResponseToDisk() throws Exception {
            byte[] expectedBytes = {1, 2, 3, 4, 5};
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/media", exchange -> {
            byte[] data = expectedBytes;
            exchange.sendResponseHeaders(200, data.length);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(data);
            }
        });
        server.start();

        try {
            String baseUrl = "http://localhost:" + server.getAddress().getPort() + "/media";
            String path = MediaDownloader.downloadToTemp(baseUrl, "bin", Map.of("Authorization", "Bearer x"));
            assertNotNull(path);

            byte[] actual = Files.readAllBytes(Path.of(path));
            assertEquals(expectedBytes.length, actual.length);
            assertEquals(expectedBytes[0], actual[0]);
            assertEquals(expectedBytes[4], actual[4]);
            assertEquals(".bin", Path.of(path).getFileName().toString().substring(
                Path.of(path).getFileName().toString().lastIndexOf('.')
            ));

            Files.deleteIfExists(Path.of(path));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testDownloadToTempForwardsCustomHeaders() throws Exception {
        AtomicReference<String> authorization = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/media", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] data = new byte[]{8, 7, 6};
            exchange.sendResponseHeaders(200, data.length);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(data);
            }
        });
        server.start();

        try {
            String baseUrl = "http://localhost:" + server.getAddress().getPort() + "/media";
            String path = MediaDownloader.downloadToTemp(baseUrl, "wav", Map.of("Authorization", "Bearer unit-test"));
            assertNotNull(path);
            assertEquals("Bearer unit-test", authorization.get());
            Files.deleteIfExists(Path.of(path));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testDownloadToTempRejectsFilesAboveConfiguredSizeLimit() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        long maxBytes = MediaContract.MAX_MEDIA_FILE_BYTES;
        server.createContext("/media", exchange -> {
            exchange.sendResponseHeaders(200, maxBytes + 1);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(new byte[] {1, 2});
            }
        });
        server.start();

        try {
            String baseUrl = "http://localhost:" + server.getAddress().getPort() + "/media";
            assertNull(MediaDownloader.downloadToTemp(baseUrl, "bin"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testDownloadToTempReturnsNullWhenHttpRequestFails() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/media", exchange -> {
            byte[] data = "unavailable".getBytes();
            exchange.sendResponseHeaders(500, data.length);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(data);
            }
        });
        server.start();

        try {
            String baseUrl = "http://localhost:" + server.getAddress().getPort() + "/media";
            assertNull(MediaDownloader.downloadToTemp(baseUrl, "bin"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testDownloadToTempFallsBackToDefaultExtensionForBlankExtension() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/media", exchange -> {
            byte[] data = new byte[]{1, 2};
            exchange.sendResponseHeaders(200, data.length);
            try (OutputStream body = exchange.getResponseBody()) {
                body.write(data);
            }
        });
        server.start();

        try {
            String baseUrl = "http://localhost:" + server.getAddress().getPort() + "/media";
            String path = MediaDownloader.downloadToTemp(baseUrl, " ");
            assertNotNull(path);
            assertTrue(Path.of(path).getFileName().toString().endsWith(".bin"));
            Files.deleteIfExists(Path.of(path));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void testMediaSizeBoundaryIsInclusive() {
        assertTrue(MediaContract.isWithinMediaLimit(-1));
        assertTrue(MediaContract.isWithinMediaLimit(MediaContract.MAX_MEDIA_FILE_BYTES));
        assertFalse(MediaContract.isWithinMediaLimit(MediaContract.MAX_MEDIA_FILE_BYTES + 1));
    }

    @Test
    void testCleanupOldFilesRemovesOldMediaEntries() throws Exception {
        Path tempDir = Paths.get(System.getProperty("java.io.tmpdir"), "jclaw-media");
        Files.createDirectories(tempDir);
        Path staleFile = tempDir.resolve("media_stale.bin");
        Path freshFile = tempDir.resolve("media_fresh.bin");

        Files.writeString(staleFile, "stale");
        Files.writeString(freshFile, "fresh");
        Files.setLastModifiedTime(staleFile, FileTime.from(Instant.now().minusSeconds(7200)));
        Files.setLastModifiedTime(freshFile, FileTime.from(Instant.now()));

        try {
            MediaDownloader.cleanupOldFiles();
            assertFalse(Files.exists(staleFile));
            assertEquals("fresh", Files.readString(freshFile));
        } finally {
            Files.deleteIfExists(staleFile);
            Files.deleteIfExists(freshFile);
        }
    }

}
