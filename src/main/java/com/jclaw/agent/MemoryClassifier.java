package com.jclaw.agent;

import java.util.Locale;
import java.util.regex.Pattern;

public class MemoryClassifier {
    private static final int MAX_CAPTURE_LENGTH = 240;
    private static final Pattern REMEMBER_PATTERN = Pattern.compile("(?i)\\bremember\\b");
    private static final Pattern PREFERENCE_PATTERN = Pattern.compile("(?i)\\b(i prefer|prefer |default to)\\b");
    private static final Pattern IDENTITY_PATTERN = Pattern.compile("(?i)\\b(my name is|call me|i am )\\b");
    private static final Pattern PROJECT_HABIT_PATTERN = Pattern.compile("(?i)\\b(we usually|we normally|we put|our convention|our docs live)\\b");

    public MemoryCaptureDecision classify(String userMessage, String assistantMessage) {
        if (userMessage == null || userMessage.isBlank()) {
            return MemoryCaptureDecision.ignore("empty");
        }

        String normalizedUser = userMessage.trim();
        if (looksLikeTransientInstruction(normalizedUser)) {
            return MemoryCaptureDecision.ignore("transient_instruction");
        }
        if (IDENTITY_PATTERN.matcher(normalizedUser).find()) {
            return new MemoryCaptureDecision("durable", "identity", 0.95, "explicit", "identity_statement");
        }
        if (REMEMBER_PATTERN.matcher(normalizedUser).find()) {
            String category = PREFERENCE_PATTERN.matcher(normalizedUser).find() ? "preferences" : "general";
            return new MemoryCaptureDecision("durable", category, 0.9, "explicit", "explicit_remember");
        }
        if (PREFERENCE_PATTERN.matcher(normalizedUser).find()) {
            return new MemoryCaptureDecision("durable", "preferences", 0.85, "explicit", "stable_preference");
        }
        if (PROJECT_HABIT_PATTERN.matcher(normalizedUser).find()) {
            return new MemoryCaptureDecision("candidate", "project", 0.65, "inferred", "project_habit");
        }
        return MemoryCaptureDecision.ignore("no_signal");
    }

    private boolean looksLikeTransientInstruction(String text) {
        if (text.length() > MAX_CAPTURE_LENGTH) {
            return true;
        }
        String normalized = text.toLowerCase(Locale.ROOT);
        if (normalized.contains("`") || normalized.contains("\n")) {
            return true;
        }
        return normalized.startsWith("use ")
            || normalized.startsWith("run ")
            || normalized.startsWith("execute ")
            || normalized.contains(" before ")
            || normalized.contains(" after ");
    }
}
