package com.jclaw.channels;

import com.jclaw.bus.MessageBus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.List;

/**
 * Abstract base class for channels providing common functionality
 * with allowlist enforcement.
 */
public abstract class AbstractChannel implements Channel {
    private static final Logger log = LoggerFactory.getLogger(AbstractChannel.class);

    protected final MessageBus messageBus;
    protected final List<String> allowFrom;
    protected volatile boolean running;

    /**
     * Constructor for channels with allowlist support
     *
     * @param messageBus The message bus for publishing/subscribing messages
     * @param allowFrom List of allowed user IDs or usernames (empty list = allow all)
     */
    protected AbstractChannel(MessageBus messageBus, List<String> allowFrom) {
        this.messageBus = messageBus;
        this.allowFrom = allowFrom != null ? allowFrom : Collections.emptyList();
        if (this.allowFrom.isEmpty()) {
            log.warn(
                "{} channel has no allow_from entries configured; all senders will be accepted. " +
                "Set channels.<channel>.allow_from to limit access.",
                getClass().getSimpleName()
            );
        }
        this.running = false;
    }

    /**
     * Check if sender is allowed based on allowlist.
     *
     * @param senderId The sender's user ID
     * @param username The sender's username (can be null)
     * @return true if sender is allowed, false otherwise
     */
    protected boolean isAllowed(String senderId, String username) {
        // Empty allowlist means allow everyone
        if (allowFrom.isEmpty()) {
            return true;
        }

        String safeSenderId = senderId == null ? "" : senderId;

        // Support compound sender IDs like "123456|alice" for parity with Go.
        String idPart = safeSenderId;
        String userPart = null;
        int senderSep = safeSenderId.indexOf('|');
        if (senderSep > 0) {
            idPart = safeSenderId.substring(0, senderSep);
            userPart = safeSenderId.substring(senderSep + 1);
        } else if (username != null && !username.isBlank()) {
            userPart = username.startsWith("@") ? username.substring(1) : username;
        }

        String senderCompound = userPart == null || userPart.isBlank()
            ? safeSenderId
            : idPart + "|" + userPart;

        for (String allowed : allowFrom) {
            if (allowed == null || allowed.isBlank()) {
                continue;
            }

            String rawAllowed = allowed.trim();
            String trimmed = rawAllowed.startsWith("@") ? rawAllowed.substring(1) : rawAllowed;

            String allowedId = trimmed;
            String allowedUser = "";
            int allowedSep = trimmed.indexOf('|');
            if (allowedSep > 0) {
                allowedId = trimmed.substring(0, allowedSep);
                allowedUser = trimmed.substring(allowedSep + 1);
            }

            if (senderCompound.equals(rawAllowed)
                || idPart.equals(rawAllowed)
                || senderCompound.equals(trimmed)
                || idPart.equals(trimmed)
                || idPart.equals(allowedId)
                || (!allowedUser.isEmpty() && senderCompound.equals(allowedUser))
                || (userPart != null && !userPart.isBlank()
                    && (userPart.equals(rawAllowed) || userPart.equals(trimmed) || userPart.equals(allowedUser)))) {
                return true;
            }
        }

        log.debug("Message from {} (username: {}) rejected by allowlist", senderId, username);
        return false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
