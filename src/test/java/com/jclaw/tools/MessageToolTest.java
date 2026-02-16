package com.jclaw.tools;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class MessageToolTest {

    @Test
    void testMessageToolSendsViaCallback() {
        MessageTool tool = new MessageTool();
        AtomicReference<String> sent = new AtomicReference<>();
        tool.setSendCallback((channel, chatId, content) ->
            sent.set(channel + ":" + chatId + ":" + content)
        );
        tool.setContext("telegram", "12345");

        ToolResult result = tool.execute(Map.of("content", "hello"));

        assertFalse(result.isError());
        assertTrue(result.silent());
        assertEquals("telegram:12345:hello", sent.get());
        assertTrue(tool.hasSentInRound());
    }

    @Test
    void testMessageToolRequiresConfiguredSender() {
        MessageTool tool = new MessageTool();
        tool.setContext("telegram", "12345");

        ToolResult result = tool.execute(Map.of("content", "hello"));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("not configured"));
    }

    @Test
    void testMessageToolRequiresTarget() {
        MessageTool tool = new MessageTool();
        tool.setSendCallback((channel, chatId, content) -> {});

        ToolResult result = tool.execute(Map.of("content", "hello"));

        assertTrue(result.isError());
        assertTrue(result.forLLM().contains("No target channel/chat"));
    }

    @Test
    void testThreadLocalContextIsolationAcrossThreads() throws Exception {
        MessageTool tool = new MessageTool();
        ConcurrentHashMap<String, String> sentByContent = new ConcurrentHashMap<>();
        tool.setSendCallback((channel, chatId, content) ->
            sentByContent.put(content, channel + ":" + chatId)
        );

        CountDownLatch threadBReady = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            executor.submit(() -> {
                try {
                    tool.setContext("telegram", "chat-a");
                    assertTrue(threadBReady.await(1, TimeUnit.SECONDS));
                    ToolResult result = tool.execute(Map.of("content", "msg-a"));
                    assertFalse(result.isError());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    done.countDown();
                }
            });

            executor.submit(() -> {
                try {
                    tool.setContext("discord", "chat-b");
                    threadBReady.countDown();
                    ToolResult result = tool.execute(Map.of("content", "msg-b"));
                    assertFalse(result.isError());
                } finally {
                    done.countDown();
                }
            });

            assertTrue(done.await(2, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }

        assertEquals("telegram:chat-a", sentByContent.get("msg-a"));
        assertEquals("discord:chat-b", sentByContent.get("msg-b"));
    }
}
