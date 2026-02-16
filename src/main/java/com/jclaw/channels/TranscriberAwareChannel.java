package com.jclaw.channels;

import com.jclaw.voice.GroqTranscriber;

/**
 * Marker interface for channels that can transcribe inbound audio/voice content.
 */
public interface TranscriberAwareChannel {
    void setTranscriber(GroqTranscriber transcriber);
}
