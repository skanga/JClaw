package com.jclaw.skills;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class SkillRiskClassifier {
    private static final List<Pattern> DANGEROUS_SHELL_PATTERNS = List.of(
        Pattern.compile("(?i)\\b(?:curl|wget)\\b[^\\n\\r]*\\|\\s*(?:bash|sh|zsh|pwsh|powershell)\\b"),
        Pattern.compile("(?i)\\b(?:sudo\\b|rm\\s+-rf\\b|del\\s+/[qsf]+\\b|format\\s+[a-z]:\\b)"),
        Pattern.compile("(?i)\\b(?:powershell|pwsh|cmd(?:\\.exe)?)\\b\\s+(?:-command|/c|/k)\\b"),
        Pattern.compile("(?i)\\b(?:python|node|perl|ruby)\\b\\s+(?:-c|-e)\\b"),
        Pattern.compile("(?i)\\b(?:chmod\\s+\\+x|ssh|scp|schtasks\\b|reg\\s+add\\b|new-scheduledtask\\b)"),
        Pattern.compile("(?i)\\b(?:remove-item\\b[^\\n\\r]*-recurse|-force|invoke-expression\\b|iex\\b)")
    );
    private static final Pattern REMOTE_URL_PATTERN = Pattern.compile("https?://\\S+", Pattern.CASE_INSENSITIVE);
    private static final Map<String, List<Pattern>> CAPABILITY_PATTERNS = buildCapabilityPatterns();

    List<SkillScanFinding> classify(String sourceName, String content, SkillManifest manifest) {
        LinkedHashMap<String, SkillScanFinding> findings = new LinkedHashMap<>();
        addDangerousShellFinding(content, findings);
        addRemoteUrlFinding(content, findings);
        addUndeclaredCapabilityFindings(content, manifest, findings);
        return new ArrayList<>(findings.values());
    }

    private void addDangerousShellFinding(String content, Map<String, SkillScanFinding> findings) {
        if (matchesAny(DANGEROUS_SHELL_PATTERNS, content)) {
            findings.put("dangerous_shell_pattern", new SkillScanFinding(
                "high",
                "dangerous_shell_pattern",
                "Contains potentially dangerous shell guidance"
            ));
        }
    }

    private void addRemoteUrlFinding(String content, Map<String, SkillScanFinding> findings) {
        if (REMOTE_URL_PATTERN.matcher(content).find()) {
            findings.put("remote_url_reference", new SkillScanFinding(
                "low",
                "remote_url_reference",
                "References a remote URL"
            ));
        }
    }

    private void addUndeclaredCapabilityFindings(String content, SkillManifest manifest, Map<String, SkillScanFinding> findings) {
        if (manifest == null) {
            return;
        }
        Set<String> declared = manifest.capabilities();
        for (Map.Entry<String, List<Pattern>> entry : CAPABILITY_PATTERNS.entrySet()) {
            String capability = entry.getKey();
            if (declared.contains(capability)) {
                continue;
            }
            if (!matchesAny(entry.getValue(), content)) {
                continue;
            }
            findings.put("undeclared_" + capability + "_capability", new SkillScanFinding(
                capabilitySeverity(capability),
                "undeclared_" + capability + "_capability",
                "Appears to require undeclared capability '" + capability + "'"
            ));
        }
    }

    private static Map<String, List<Pattern>> buildCapabilityPatterns() {
        Map<String, List<Pattern>> patterns = new LinkedHashMap<>();
        patterns.put("read", List.of(
            Pattern.compile("(?i)\\b(?:read|open|view|inspect|cat|load)\\b")
        ));
        patterns.put("write", List.of(
            Pattern.compile("(?i)\\b(?:write|edit|modify|update|create|delete|remove|rename|append|patch|save)\\b")
        ));
        patterns.put("shell", List.of(
            Pattern.compile("(?i)\\b(?:bash|sh|zsh|powershell|pwsh|cmd(?:\\.exe)?|shell|terminal|command)\\b"),
            Pattern.compile("`[^`]*(?:bash|sh|zsh|powershell|pwsh|cmd(?:\\.exe)?)[^`]*`", Pattern.CASE_INSENSITIVE)
        ));
        patterns.put("network", List.of(
            Pattern.compile("(?i)\\b(?:http|https|api|fetch|download|upload|curl|wget|ssh|scp|request)\\b"),
            REMOTE_URL_PATTERN
        ));
        patterns.put("message", List.of(
            Pattern.compile("(?i)\\b(?:message|notify|post|send|telegram|slack|discord|whatsapp|email)\\b")
        ));
        patterns.put("subagent", List.of(
            Pattern.compile("(?i)\\b(?:subagent|delegate|spawn|handoff)\\b")
        ));
        patterns.put("cron", List.of(
            Pattern.compile("(?i)\\b(?:cron|schedule|scheduled|hourly|daily|weekly)\\b")
        ));
        patterns.put("media", List.of(
            Pattern.compile("(?i)\\b(?:media|image|audio|video|transcribe|ocr|screenshot|attachment)\\b")
        ));
        return patterns;
    }

    private boolean matchesAny(List<Pattern> patterns, String content) {
        for (Pattern pattern : patterns) {
            if (pattern.matcher(content).find()) {
                return true;
            }
        }
        return false;
    }

    private String capabilitySeverity(String capability) {
        return switch (capability) {
            case "shell", "network" -> "medium";
            default -> "medium";
        };
    }
}
