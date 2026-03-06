package com.jclaw.providers.backends.langchain;

import com.jclaw.util.HttpResponseReader;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.http.client.FormDataFile;
import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpMethod;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;
import okhttp3.*;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Minimal OkHttp-backed implementation of LangChain4j HttpClient.
 */
public class OkHttpLangChainClient implements HttpClient {
    private static final MediaType DEFAULT_JSON = MediaType.get("application/json; charset=utf-8");
    private static final MediaType DEFAULT_FORM = MediaType.get("application/x-www-form-urlencoded");
    private static final MediaType DEFAULT_OCTET = MediaType.get("application/octet-stream");

    private final OkHttpClient client;

    public OkHttpLangChainClient(OkHttpClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public SuccessfulHttpResponse execute(HttpRequest request) throws HttpException {
        Request okRequest = buildRequest(request);
        try (Response response = client.newCall(okRequest).execute()) {
            String body = HttpResponseReader.readBodyAsString(response.body());
            if (!response.isSuccessful()) {
                throw new HttpException(response.code(), body);
            }
            return SuccessfulHttpResponse.builder()
                .statusCode(response.code())
                .headers(response.headers().toMultimap())
                .body(body)
                .build();
        } catch (HttpException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public void execute(HttpRequest request, ServerSentEventParser parser, ServerSentEventListener listener) {
        Request okRequest = buildRequest(request);
        Response response = null;
        try {
            response = client.newCall(okRequest).execute();
            if (!response.isSuccessful()) {
                String body = HttpResponseReader.readBodyAsString(response.body());
                throw new HttpException(response.code(), body);
            }
            SuccessfulHttpResponse open = SuccessfulHttpResponse.builder()
                .statusCode(response.code())
                .headers(response.headers().toMultimap())
                .body("") // body streamed separately
                .build();
            if (listener != null) {
                listener.onOpen(open);
            }
            parser.parse(response.body().byteStream(), listener);
        } catch (Exception e) {
            if (listener != null) {
                listener.onError(e);
            }
        } finally {
            if (response != null) {
                response.close();
            }
            if (listener != null) {
                listener.onClose();
            }
        }
    }

    private Request buildRequest(HttpRequest request) {
        Request.Builder builder = new Request.Builder().url(request.url());
        // headers
        if (request.headers() != null) {
            request.headers().forEach((k, vList) -> {
                if (k == null) {
                    return;
                }
                for (String v : vList) {
                    if (v != null) {
                        builder.addHeader(k, v);
                    }
                }
            });
        }

        // method + body
        HttpMethod method = request.method();
        RequestBody body = buildRequestBody(request);
        switch (method) {
            case GET -> builder.get();
            case DELETE -> builder.delete(body != null ? body : RequestBody.create(new byte[0]));
            case POST -> builder.post(body != null ? body : RequestBody.create(new byte[0]));
            default -> builder.method(method.name(), body);
        }

        return builder.build();
    }

    private RequestBody buildRequestBody(HttpRequest request) {
        Map<String, String> formFields = request.formDataFields();
        Map<String, FormDataFile> formFiles = request.formDataFiles();
        if (formFields != null && !formFields.isEmpty() || formFiles != null && !formFiles.isEmpty()) {
            MultipartBody.Builder mb = new MultipartBody.Builder().setType(MultipartBody.FORM);
            if (formFields != null) {
                formFields.forEach((k, v) -> {
                    if (k != null && v != null) {
                        mb.addFormDataPart(k, v);
                    }
                });
            }
            if (formFiles != null) {
                formFiles.forEach((k, file) -> {
                    if (k == null || file == null) {
                        return;
                    }
                    MediaType type = file.contentType() == null || file.contentType().isBlank()
                        ? DEFAULT_OCTET
                        : MediaType.get(file.contentType());
                    mb.addFormDataPart(k, file.fileName(), RequestBody.create(file.content(), type));
                });
            }
            return mb.build();
        }

        String body = request.body();
        if (body == null) {
            return null;
        }

        MediaType contentType = contentTypeFromHeaders(request.headers());
        return RequestBody.create(body, contentType != null ? contentType : DEFAULT_JSON);
    }

    private MediaType contentTypeFromHeaders(Map<String, List<String>> headers) {
        if (headers == null) {
            return null;
        }
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase("Content-Type")) {
                List<String> values = entry.getValue();
                if (values != null && !values.isEmpty()) {
                    String first = values.get(0);
                    if (first != null && !first.isBlank()) {
                        return MediaType.get(first);
                    }
                }
            }
        }
        return null;
    }
}
