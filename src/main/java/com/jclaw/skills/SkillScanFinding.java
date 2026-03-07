package com.jclaw.skills;

public record SkillScanFinding(
    String severity,
    String code,
    String message
) {
    public boolean blocking() {
        return "critical".equalsIgnoreCase(severity) || "high".equalsIgnoreCase(severity);
    }
}
