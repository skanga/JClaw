package com.jclaw.agent;

public record MemoryCaptureDecision(
    String tier,
    String category,
    double confidence,
    String captureMode,
    String reason
) {
    public static MemoryCaptureDecision ignore(String reason) {
        return new MemoryCaptureDecision("ignore", "none", 0.0, "none", reason);
    }
}
