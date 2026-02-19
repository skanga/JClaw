package com.jclaw.util;

import okio.BufferedSource;
import okhttp3.ResponseBody;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

public final class HttpResponseReader {
    private static final int BUFFER_SIZE = 8192;
    public static final long DEFAULT_MAX_BYTES = 2_097_152L;

    private HttpResponseReader() {
    }

    public static String readBodyAsString(ResponseBody body) throws IOException {
        return readBodyAsString(body, DEFAULT_MAX_BYTES, StandardCharsets.UTF_8);
    }

    public static String readBodyAsString(ResponseBody body, long maxBytes) throws IOException {
        return readBodyAsString(body, maxBytes, StandardCharsets.UTF_8);
    }

    public static String readBodyAsString(ResponseBody body, Charset charset) throws IOException {
        return readBodyAsString(body, DEFAULT_MAX_BYTES, charset);
    }

    public static String readBodyAsString(InputStream stream) throws IOException {
        return readBodyAsString(stream, DEFAULT_MAX_BYTES, StandardCharsets.UTF_8);
    }

    public static String readBodyAsString(InputStream stream, long maxBytes) throws IOException {
        return readBodyAsString(stream, maxBytes, StandardCharsets.UTF_8);
    }

    public static String readBodyAsString(ResponseBody body, long maxBytes, Charset charset) throws IOException {
        if (body == null) {
            return "";
        }
        return new String(readBodyBytes(body, maxBytes), charset == null ? StandardCharsets.UTF_8 : charset);
    }

    public static byte[] readBodyBytes(ResponseBody body, long maxBytes) throws IOException {
        if (body == null) {
            return new byte[0];
        }
        long limit = maxBytes > 0 ? maxBytes : DEFAULT_MAX_BYTES;
        long declaredLength = body.contentLength();
        if (declaredLength > limit) {
            throw new IOException(
                "HTTP response body too large: " + declaredLength + " bytes (limit " + limit + ")"
            );
        }

        BufferedSource source = body.source();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[BUFFER_SIZE];
        long total = 0L;

        while (true) {
            int read = source.read(buffer);
            if (read == -1) {
                break;
            }
            if (read == 0) {
                continue;
            }
            if (total + read > limit) {
                throw new IOException("HTTP response body exceeded limit of " + limit + " bytes");
            }
            output.write(buffer, 0, read);
            total += read;
        }

        return output.toByteArray();
    }

    public static String readBodyAsString(InputStream stream, long maxBytes, Charset charset) throws IOException {
        if (stream == null) {
            return "";
        }

        long limit = maxBytes > 0 ? maxBytes : DEFAULT_MAX_BYTES;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[BUFFER_SIZE];
        long total = 0L;

        while (true) {
            int read = stream.read(buffer);
            if (read == -1) {
                break;
            }
            if (total + read > limit) {
                throw new IOException("HTTP response body exceeded limit of " + limit + " bytes");
            }
            output.write(buffer, 0, read);
            total += read;
        }

        return output.toString(charset == null ? StandardCharsets.UTF_8 : charset);
    }
}
