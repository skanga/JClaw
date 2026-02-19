package com.jclaw.providers.backends.copilot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jclaw.runtime.ExecutionContext;
import com.jclaw.util.JsonMappers;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GrpcCopilotSessionClientTest {

    @Test
    void sendBuildsPromptFromJsonAndReturnsAgentChunks() throws Exception {
        try (FakeCopilotServer server = new FakeCopilotServer((index, request, writer) -> {
            return switch (index) {
                case 1 -> {
                    sendResultResponse(writer, request.path("id").asInt(), Map.of("protocolVersion", 1));
                    yield true;
                }
                case 2 -> {
                    sendResultResponse(writer, request.path("id").asInt(), Map.of("sessionId", "session-1"));
                    yield true;
                }
                case 3 -> {
                    sendSessionUpdate(writer, "Hello ");
                    sendSessionUpdate(writer, "world");
                    sendResultResponse(writer, request.path("id").asInt(), Map.of("stopReason", "end_turn"));
                    yield false;
                }
                default -> false;
            };
        })) {
            server.awaitStarted();
            GrpcCopilotSessionClient client = new GrpcCopilotSessionClient(
                "127.0.0.1:" + server.port()
            );

            CopilotSessionClient.CopilotSessionResponse response = client.send(
                ExecutionContext.none(),
                "gpt-4.1",
                "[{\"role\":\"user\",\"content\":\"Hi\"},{\"role\":\"assistant\",\"content\":\"Hello\"}]"
            );

            assertEquals("Hello world", response.content());
            assertEquals("end_turn", response.stopReason());
            assertTrue(server.awaitCompletion(2_000));

            List<JsonNode> frames = server.receivedFrames();
            assertEquals(3, frames.size());
            assertEquals("initialize", frames.get(0).path("method").asText());
            assertEquals("session/new", frames.get(1).path("method").asText());
            assertEquals("session/prompt", frames.get(2).path("method").asText());
            assertEquals(1, frames.get(0).path("id").asInt());
            assertEquals(2, frames.get(1).path("id").asInt());
            assertEquals(3, frames.get(2).path("id").asInt());

            ArrayNode prompt = (ArrayNode) frames.get(2).path("params").path("prompt");
            assertEquals(2, prompt.size());
            assertEquals("user", prompt.get(0).path("role").asText());
            assertEquals("Hi", prompt.get(0).path("content").asText());
            assertEquals("assistant", prompt.get(1).path("role").asText());
            assertEquals("Hello", prompt.get(1).path("content").asText());
        }
    }

    @Test
    void sendFallsBackToRawPromptWhenPromptNotValidJsonArray() throws Exception {
        try (FakeCopilotServer server = new FakeCopilotServer((index, request, writer) -> {
            return switch (index) {
                case 1 -> {
                    sendResultResponse(writer, request.path("id").asInt(), Map.of("protocolVersion", 1));
                    yield true;
                }
                case 2 -> {
                    sendResultResponse(writer, request.path("id").asInt(), Map.of("sessionId", "session-1"));
                    yield true;
                }
                case 3 -> {
                    sendResultResponse(writer, request.path("id").asInt(), Map.of("stopReason", "tool_calls"));
                    yield false;
                }
                default -> false;
            };
        })) {
            server.awaitStarted();
            GrpcCopilotSessionClient client = new GrpcCopilotSessionClient(
                "127.0.0.1:" + server.port()
            );

            CopilotSessionClient.CopilotSessionResponse response = client.send(
                ExecutionContext.none(),
                "gpt-4.1",
                "  some plain prompt  "
            );

            assertEquals("", response.content());
            assertEquals("tool_calls", response.stopReason());

            List<JsonNode> frames = server.receivedFrames();
            assertEquals(3, frames.size());
            JsonNode promptNode = frames.get(2).path("params").path("prompt");
            assertEquals("some plain prompt", promptNode.asText());
        }
    }

    @Test
    void sendRejectsSessionWithoutId() throws Exception {
        try (FakeCopilotServer server = new FakeCopilotServer((index, request, writer) -> {
            return switch (index) {
                case 1 -> {
                    sendResultResponse(writer, request.path("id").asInt(), Map.of("protocolVersion", 1));
                    yield true;
                }
                case 2 -> {
                    sendResultResponse(writer, request.path("id").asInt(), Map.of());
                    yield false;
                }
                default -> false;
            };
        })) {
            server.awaitStarted();
            GrpcCopilotSessionClient client = new GrpcCopilotSessionClient("127.0.0.1:" + server.port());

            IllegalStateException error = assertThrows(
                IllegalStateException.class,
                () -> client.send(ExecutionContext.none(), "gpt-4.1", "hello")
            );
            assertEquals("GitHub Copilot did not return a session ID.", error.getMessage());
        }
    }

    @Test
    void sendMapsPromptRequestErrorToIllegalStateException() throws Exception {
        try (FakeCopilotServer server = new FakeCopilotServer((index, request, writer) -> {
            return switch (index) {
                case 1 -> {
                    sendResultResponse(writer, request.path("id").asInt(), Map.of("protocolVersion", 1));
                    yield true;
                }
                case 2 -> {
                    sendResultResponse(writer, request.path("id").asInt(), Map.of("sessionId", "session-1"));
                    yield true;
                }
                case 3 -> {
                    sendErrorResponse(writer, request.path("id").asInt(), "request failed");
                    yield false;
                }
                default -> false;
            };
        })) {
            server.awaitStarted();
            GrpcCopilotSessionClient client = new GrpcCopilotSessionClient("127.0.0.1:" + server.port());

            IllegalStateException error = assertThrows(
                IllegalStateException.class,
                () -> client.send(ExecutionContext.none(), "gpt-4.1", "hello")
            );
            assertEquals("GitHub Copilot session/prompt failed: request failed", error.getMessage());
        }
    }

    @Test
    void sendRejectsMissingApiBase() {
        GrpcCopilotSessionClient client = new GrpcCopilotSessionClient(" ");

        IllegalArgumentException error = assertThrows(
            IllegalArgumentException.class,
            () -> client.send(ExecutionContext.none(), "gpt-4.1", "hello")
        );
        assertEquals("github_copilot api_base is missing", error.getMessage());
    }

    private static void sendResultResponse(BufferedWriter writer, int requestId, Object result) throws IOException {
        ObjectNode frame = JsonMappers.json().createObjectNode();
        frame.put("jsonrpc", "2.0");
        frame.put("id", requestId);
        frame.set("result", JsonMappers.json().valueToTree(result));
        sendFrame(writer, frame);
    }

    private static void sendErrorResponse(BufferedWriter writer, int requestId, String message) throws IOException {
        ObjectNode error = JsonMappers.json().createObjectNode();
        error.put("message", message);

        ObjectNode frame = JsonMappers.json().createObjectNode();
        frame.put("jsonrpc", "2.0");
        frame.put("id", requestId);
        frame.set("error", error);
        sendFrame(writer, frame);
    }

    private static void sendSessionUpdate(BufferedWriter writer, String chunk) throws IOException {
        ObjectNode content = JsonMappers.json().createObjectNode();
        content.put("type", "text");
        content.put("text", chunk);

        ObjectNode update = JsonMappers.json().createObjectNode();
        update.put("sessionUpdate", "agent_message_chunk");
        update.set("content", content);

        ObjectNode params = JsonMappers.json().createObjectNode();
        params.set("update", update);

        ObjectNode frame = JsonMappers.json().createObjectNode();
        frame.put("jsonrpc", "2.0");
        frame.put("method", "session/update");
        frame.set("params", params);
        sendFrame(writer, frame);
    }

    private static void sendFrame(BufferedWriter writer, JsonNode frame) throws IOException {
        writer.write(frame.toString());
        writer.newLine();
        writer.flush();
    }

    @FunctionalInterface
    private interface FrameHandler {
        boolean handle(int index, JsonNode request, BufferedWriter writer) throws IOException;
    }

    private static final class FakeCopilotServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final Thread thread;
        private final FrameHandler handler;
        private final List<JsonNode> receivedFrames = new ArrayList<>();
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch completed = new CountDownLatch(1);

        private FakeCopilotServer(FrameHandler handler) throws IOException {
            this.handler = handler;
            this.serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            this.thread = new Thread(this::run, "fake-copilot-server");
            this.thread.setDaemon(true);
            this.thread.start();
        }

        private void run() {
            try {
                started.countDown();
                try (Socket socket = serverSocket.accept();
                     BufferedReader reader = new BufferedReader(
                         new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)
                     );
                     BufferedWriter writer = new BufferedWriter(
                         new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8)
                     )) {
                    int index = 0;
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.isBlank()) {
                            continue;
                        }
                        JsonNode frame = JsonMappers.json().readTree(line);
                        receivedFrames.add(frame);
                        index++;
                        if (!handler.handle(index, frame, writer)) {
                            break;
                        }
                    }
                }
            } catch (Exception ignored) {
                // test assertion failures should surface through test expectations on behavior.
            } finally {
                completed.countDown();
            }
        }

        private int port() {
            return serverSocket.getLocalPort();
        }

        private void awaitStarted() throws InterruptedException {
            assertTrue(started.await(1, TimeUnit.SECONDS));
        }

        private boolean awaitCompletion(long timeoutMs) throws InterruptedException {
            return completed.await(timeoutMs, TimeUnit.MILLISECONDS);
        }

        private List<JsonNode> receivedFrames() {
            return receivedFrames;
        }

        @Override
        public void close() {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            thread.interrupt();
            try {
                thread.join(1_000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
