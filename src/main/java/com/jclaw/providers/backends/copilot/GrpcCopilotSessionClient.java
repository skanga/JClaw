package com.jclaw.providers.backends.copilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.util.JsonMappers;
import com.jclaw.version.VersionInfo;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class GrpcCopilotSessionClient implements CopilotSessionClient {
    private static final String JSON_RPC_VERSION = "2.0";
    private static final int ACP_PROTOCOL_VERSION = 1;
    private static final long DEFAULT_TIMEOUT_MS = 120_000L;
    private static final int CONNECT_TIMEOUT_MS = 5_000;

    private final String apiBase;
    private final AtomicInteger requestId = new AtomicInteger(1);

    public GrpcCopilotSessionClient(String apiBase) {
        this.apiBase = apiBase;
    }

    @Override
    public CopilotSessionResponse send(ExecutionContext context, String model, String prompt) {
        ExecutionContext effectiveContext = context == null ? ExecutionContext.none() : context;
        effectiveContext.throwIfCancelled();

        Endpoint endpoint = parseEndpoint();

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(endpoint.host(), endpoint.port()), CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(effectiveReadTimeoutMs(effectiveContext));

            try (
                BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))
            ) {
                initializeSession(reader, writer, effectiveContext);
                String sessionId = openSession(reader, writer, effectiveContext);
                JsonNode promptPayload = buildPromptPayload(model, prompt);
                CopilotSessionResponse response = sendPrompt(
                    reader,
                    writer,
                    sessionId,
                    promptPayload,
                    effectiveContext
                );
                return response;
            }
        } catch (IOException e) {
            throw new IllegalStateException("GitHub Copilot transport failed for apiBase=" + apiBase, e);
        }
    }

    private void initializeSession(BufferedReader reader, BufferedWriter writer, ExecutionContext context) throws IOException {
        int id = requestId.getAndIncrement();
        Map<String, Object> clientCapabilities = new LinkedHashMap<>();
        clientCapabilities.put("terminal", true);

        Map<String, Object> fs = new LinkedHashMap<>();
        fs.put("readTextFile", true);
        fs.put("writeTextFile", true);
        clientCapabilities.put("fs", fs);

        Map<String, String> clientInfo = new LinkedHashMap<>();
        clientInfo.put("name", "jclaw");
        clientInfo.put("title", "JClaw");
        clientInfo.put("version", VersionInfo.version());

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("protocolVersion", ACP_PROTOCOL_VERSION);
        params.put("clientCapabilities", clientCapabilities);
        params.put("clientInfo", clientInfo);

        sendRpcMessage(writer, "initialize", id, params);
        awaitResult(reader, writer, id, context);
    }

    private String openSession(BufferedReader reader, BufferedWriter writer, ExecutionContext context) throws IOException {
        int id = requestId.getAndIncrement();
        Map<String, Object> sessionParams = new LinkedHashMap<>();
        sessionParams.put("cwd", System.getProperty("user.dir", "/"));
        sessionParams.put("mcpServers", new Object[0]);

        sendRpcMessage(writer, "session/new", id, sessionParams);
        JsonNode result = awaitResult(reader, writer, id, context);
        String sessionId = result.path("sessionId").asText(null);

        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalStateException("GitHub Copilot did not return a session ID.");
        }

        return sessionId;
    }

    private CopilotSessionResponse sendPrompt(
        BufferedReader reader,
        BufferedWriter writer,
        String sessionId,
        JsonNode promptPayload,
        ExecutionContext context
    ) throws IOException {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("sessionId", sessionId);
        params.put("prompt", promptPayload == null ? JsonMappers.json().getNodeFactory().textNode("") : promptPayload);

        int id = requestId.getAndIncrement();
        sendRpcMessage(writer, "session/prompt", id, params);

        StringBuilder output = new StringBuilder();
        String stopReason = "end_turn";
        while (true) {
            context.throwIfCancelled();

            JsonNode frame = readFrame(reader, context);
            if (frame == null) {
                throw new EOFException("GitHub Copilot closed the session unexpectedly.");
            }
            if (!frame.path("jsonrpc").asText(JSON_RPC_VERSION).equals(JSON_RPC_VERSION)) {
                continue;
            }

            JsonNode frameId = frame.get("id");
            if (frame.has("result") && idsMatch(frameId, id)) {
                JsonNode result = frame.path("result");
                stopReason = result.path("stopReason").asText("end_turn");
                return new CopilotSessionResponse(output.toString().trim(), stopReason);
            }

            if (frame.has("error") && idsMatch(frameId, id)) {
                String message = frame.path("error").path("message").asText("request failed");
                throw new IllegalStateException("GitHub Copilot session/prompt failed: " + message);
            }

            if (frame.has("method")) {
                String method = frame.get("method").asText("");
                if ("session/update".equals(method)) {
                    String chunk = parseAgentChunk(frame);
                    if (!chunk.isBlank()) {
                        output.append(chunk);
                    }
                    continue;
                }

                if (frameId != null && !frameId.isNull()) {
                    if ("session/request_permission".equals(method)) {
                        ObjectNode permissionResponse = JsonMappers.json().createObjectNode();
                        ObjectNode outcome = JsonMappers.json().createObjectNode();
                        outcome.put("outcome", "cancelled");
                        permissionResponse.set("outcome", outcome);
                        sendRpcResponse(writer, frameId, permissionResponse);
                        continue;
                    }

                    sendRpcError(
                        writer,
                        frameId,
                        -32601,
                        "Unsupported request from client: " + method
                    );
                }
            }
        }
    }

    private void sendRpcMessage(BufferedWriter writer, String method, int id, Map<String, Object> params) throws IOException {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("jsonrpc", JSON_RPC_VERSION);
        message.put("id", id);
        message.put("method", method);
        message.put("params", params);

        writeFrame(writer, JsonMappers.json().valueToTree(message));
    }

    private void sendRpcResponse(BufferedWriter writer, JsonNode requestId, JsonNode result) throws IOException {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("jsonrpc", JSON_RPC_VERSION);
        message.put("id", requestId);
        message.put("result", result);

        writeFrame(writer, JsonMappers.json().valueToTree(message));
    }

    private void sendRpcError(BufferedWriter writer, JsonNode requestId, int code, String msg) throws IOException {
        ObjectNode error = JsonMappers.json().createObjectNode();
        error.put("code", code);
        error.put("message", msg);

        Map<String, Object> message = new LinkedHashMap<>();
        message.put("jsonrpc", JSON_RPC_VERSION);
        message.put("id", requestId);
        message.put("error", error);
        writeFrame(writer, JsonMappers.json().valueToTree(message));
    }

    private JsonNode awaitResult(BufferedReader reader, BufferedWriter writer, int requestId, ExecutionContext context)
        throws IOException {
        while (true) {
            context.throwIfCancelled();
            JsonNode frame = readFrame(reader, context);
            if (frame == null) {
                throw new EOFException("GitHub Copilot closed connection before returning response.");
            }
            if (!frame.path("jsonrpc").asText(JSON_RPC_VERSION).equals(JSON_RPC_VERSION)) {
                continue;
            }

            if (frame.has("method") && frame.get("id") != null && !frame.get("id").isNull()) {
                if ("session/request_permission".equals(frame.get("method").asText())) {
                    ObjectNode permissionResponse = JsonMappers.json().createObjectNode();
                    ObjectNode outcome = JsonMappers.json().createObjectNode();
                    outcome.put("outcome", "cancelled");
                    permissionResponse.set("outcome", outcome);
                    sendRpcResponse(writer, frame.get("id"), permissionResponse);
                }
                continue;
            }

            if (frame.has("result") && idsMatch(frame.get("id"), requestId)) {
                return frame.get("result");
            }

            if (frame.has("error") && idsMatch(frame.get("id"), requestId)) {
                String msg = frame.path("error").path("message").asText("request failed");
                throw new IllegalStateException("GitHub Copilot request failed: " + msg);
            }
        }
    }

    private JsonNode readFrame(BufferedReader reader, ExecutionContext context) throws IOException {
        while (true) {
            context.throwIfCancelled();
            try {
                String line = reader.readLine();
                if (line == null) {
                    return null;
                }
                if (line.isBlank()) {
                    continue;
                }
                return JsonMappers.json().readTree(line.strip());
            } catch (SocketTimeoutException e) {
                continue;
            }
        }
    }

    private void writeFrame(BufferedWriter writer, JsonNode value) throws IOException {
        String json = JsonMappers.json().writeValueAsString(value);
        writer.write(json);
        writer.write('\n');
        writer.flush();
    }

    private boolean idsMatch(JsonNode actual, int expected) {
        if (actual == null || actual.isMissingNode() || actual.isNull()) {
            return false;
        }
        if (actual.isNumber()) {
            return actual.asLong() == expected;
        }
        if (actual.isTextual()) {
            return actual.asText().equals(String.valueOf(expected));
        }
        return false;
    }

    private String parseAgentChunk(JsonNode updateFrame) {
        JsonNode update = updateFrame.path("params").path("update");
        if (!"agent_message_chunk".equals(update.path("sessionUpdate").asText())) {
            return "";
        }

        JsonNode content = update.path("content");
        if (!"text".equals(content.path("type").asText())) {
            return "";
        }
        return content.path("text").asText("");
    }

    private int effectiveReadTimeoutMs(ExecutionContext context) {
        long remaining = context == null ? DEFAULT_TIMEOUT_MS : context.remainingMillis();
        if (context == null || remaining == Long.MAX_VALUE) {
            return 1000;
        }
        if (remaining <= 0) {
            return 250;
        }
        return (int) Math.min(5000L, Math.max(250L, remaining));
    }

    private JsonNode buildPromptPayload(String model, String prompt) {
        if (prompt == null) {
            return JsonMappers.json().getNodeFactory().textNode("");
        }

        String rawPrompt = prompt.strip();
        if (rawPrompt.isEmpty()) {
            return JsonMappers.json().getNodeFactory().textNode("");
        }

        try {
            JsonNode parsed = JsonMappers.json().readTree(rawPrompt);
            if (parsed.isArray()) {
                return parsed;
            }
        } catch (Exception e) {
            // fall through to raw prompt
        }

        return JsonMappers.json().getNodeFactory().textNode(rawPrompt);
    }

    private Endpoint parseEndpoint() {
        String raw = apiBase == null ? "" : apiBase.strip();
        if (raw.isBlank()) {
            throw new IllegalArgumentException("github_copilot api_base is missing");
        }

        String candidate = raw.contains("://") ? raw : "tcp://" + raw;
        URI uri = URI.create(candidate);

        String host = uri.getHost();
        int port = uri.getPort();

        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Unable to parse github_copilot api_base host: " + apiBase);
        }
        if (port <= 0) {
            port = 4321;
        }

        return new Endpoint(host, port);
    }

    private record Endpoint(String host, int port) {}
}
 
