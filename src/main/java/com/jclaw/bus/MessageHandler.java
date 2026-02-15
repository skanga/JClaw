package com.jclaw.bus;

/**
 * Handler for processing inbound messages from channels
 */
@FunctionalInterface
public interface MessageHandler {
    void handle(InboundMessage message) throws Exception;
}
