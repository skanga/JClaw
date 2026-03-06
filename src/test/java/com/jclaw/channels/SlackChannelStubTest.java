package com.jclaw.channels;

import com.jclaw.bus.MessageBus;
import com.jclaw.bus.OutboundMessage;
import com.jclaw.config.Config;
import com.slack.api.Slack;
import com.slack.api.methods.MethodsClient;
import com.slack.api.RequestConfigurator;
import com.slack.api.methods.request.auth.AuthTestRequest;
import com.slack.api.methods.request.chat.ChatPostMessageRequest;
import com.slack.api.methods.request.reactions.ReactionsAddRequest;
import com.slack.api.methods.response.auth.AuthTestResponse;
import com.slack.api.methods.response.chat.ChatPostMessageResponse;
import com.slack.api.methods.response.reactions.ReactionsAddResponse;
import com.slack.api.model.File;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SlackChannelStubTest {

    @Test
    void sendSkipsWhenNotRunning() throws Exception {
        Config.SlackConfig cfg = new Config.SlackConfig(true, "bot", "app", List.of());
        SlackChannel channel = new SlackChannel(cfg, new MessageBus());
        MethodsClient methods = mock(MethodsClient.class);
        Slack slack = mockSlack(methods);
        channel.setSlackClientForTests(slack);

        channel.send(new OutboundMessage("slack", "chat", "hi", null, null));

        verifyNoInteractions(methods);
    }

    @Test
    void sendFallsBackToWebApiAndAddsReaction() throws Exception {
        Config.SlackConfig cfg = new Config.SlackConfig(true, "bot", "app", List.of());
        SlackChannel channel = new SlackChannel(cfg, new MessageBus());
        MethodsClient methods = mock(MethodsClient.class);
        ChatPostMessageResponse chatResponse = new ChatPostMessageResponse();
        chatResponse.setOk(true);
        ReactionsAddResponse reactionsResponse = new ReactionsAddResponse();
        reactionsResponse.setOk(true);
        when(methods.chatPostMessage(
            ArgumentMatchers.<RequestConfigurator<ChatPostMessageRequest.ChatPostMessageRequestBuilder>>any()
        )).thenReturn(chatResponse);
        when(methods.reactionsAdd(
            ArgumentMatchers.<RequestConfigurator<ReactionsAddRequest.ReactionsAddRequestBuilder>>any()
        )).thenReturn(reactionsResponse);
        Slack slack = mockSlack(methods);
        channel.setSlackClientForTests(slack);
        channel.running = true; // same package access

        // Track pending responder that forces fallback to Web API
        channel.trackPendingState("C1", new SlackChannel.MessageRef("chan", "ts"), content -> {
            throw new Exception("fail responder");
        });

        channel.send(new OutboundMessage("slack", "C1", "hello", null, null));

        verify(methods, atLeastOnce()).chatPostMessage(
            ArgumentMatchers.<RequestConfigurator<ChatPostMessageRequest.ChatPostMessageRequestBuilder>>any()
        );
        verify(methods, atLeastOnce()).reactionsAdd(
            ArgumentMatchers.<RequestConfigurator<ReactionsAddRequest.ReactionsAddRequestBuilder>>any()
        );
        assertTrue(channel.pendingResponses.isEmpty());
        assertTrue(channel.pendingAcks.isEmpty());
    }

    @Test
    void prunePendingStateDropsExpiredEntries() {
        Config.SlackConfig cfg = new Config.SlackConfig(true, "bot", "app", List.of());
        SlackChannel channel = new SlackChannel(cfg, new MessageBus());
        channel.trackPendingState("old", new SlackChannel.MessageRef("chan", "ts"), null);

        channel.prunePendingState(System.currentTimeMillis() + 400_000);

        assertFalse(channel.pendingStateCreatedAt.containsKey("old"));
    }

    @Test
    void downloadSlackFileReturnsNullWhenUrlMissing() {
        Config.SlackConfig cfg = new Config.SlackConfig(true, "bot", "app", List.of());
        SlackChannel channel = new SlackChannel(cfg, new MessageBus());
        File file = new File();
        file.setId("F1");
        file.setName("test.bin");

        assertNull(channel.downloadSlackFile(file));
    }

    private Slack mockSlack(MethodsClient methods) throws Exception {
        Slack slack = mock(Slack.class);
        when(slack.methods(any(String.class))).thenReturn(methods);
        AuthTestResponse auth = new AuthTestResponse();
        auth.setOk(true);
        auth.setUserId("U1");
        when(methods.authTest(
            ArgumentMatchers.<RequestConfigurator<AuthTestRequest.AuthTestRequestBuilder>>any()
        )).thenReturn(auth);
        return slack;
    }
}
