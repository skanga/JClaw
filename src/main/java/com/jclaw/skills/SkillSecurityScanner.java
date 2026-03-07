package com.jclaw.skills;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public class SkillSecurityScanner {
    private static final Pattern FRONTMATTER_PATTERN = Pattern.compile("(?s)^---\\s*.*?\\R---\\s*");

    private final SkillManifestLoader manifestLoader;
    private final SkillAuditPolicy auditPolicy;
    private final SkillRiskClassifier riskClassifier;

    public SkillSecurityScanner() {
        this(new SkillManifestLoader(), new SkillAuditPolicy(), new SkillRiskClassifier());
    }

    SkillSecurityScanner(SkillManifestLoader manifestLoader, SkillAuditPolicy auditPolicy, SkillRiskClassifier riskClassifier) {
        this.manifestLoader = manifestLoader;
        this.auditPolicy = auditPolicy;
        this.riskClassifier = riskClassifier;
    }

    public SkillScanReport scan(Path skillDirectory) throws IOException {
        String skillName = skillDirectory.getFileName() == null ? skillDirectory.toString() : skillDirectory.getFileName().toString();
        LinkedHashMap<String, SkillScanFinding> findings = new LinkedHashMap<>();

        SkillManifest manifest = loadManifest(skillDirectory, findings);

        Path skillFile = skillDirectory.resolve("SKILL.md");
        if (!Files.exists(skillFile)) {
            addFinding(findings, new SkillScanFinding("high", "missing_skill_md", "SKILL.md is required"));
            return report(skillName, skillDirectory, findings);
        }

        String skillContent = Files.readString(skillFile);
        boolean reportMissingManifest = manifest == null && !findings.containsKey("invalid_manifest");
        addFindings(findings, scanSkillDocument(skillName, skillContent, manifest, reportMissingManifest));
        scanAdditionalFiles(skillDirectory, manifest, findings);
        return report(skillName, skillDirectory, findings);
    }

    public SkillScanReport scan(String skillName, Path skillDirectory, String skillContent, SkillManifest manifest) {
        LinkedHashMap<String, SkillScanFinding> findings = new LinkedHashMap<>();
        addFindings(findings, scanSkillDocument(skillName, skillContent, manifest, manifest == null));
        return report(skillName, skillDirectory, findings);
    }

    private SkillManifest loadManifest(Path skillDirectory, Map<String, SkillScanFinding> findings) {
        try {
            Optional<SkillManifestLoader.LoadedManifest> loadedManifest = manifestLoader.loadOptional(skillDirectory);
            if (loadedManifest.isPresent()) {
                return loadedManifest.get().manifest();
            }
            addFinding(findings, new SkillScanFinding("high", "missing_manifest", "Skill manifest is required"));
        } catch (IOException e) {
            addFinding(findings, new SkillScanFinding("high", "invalid_manifest", e.getMessage()));
        }
        return null;
    }

    private List<SkillScanFinding> scanSkillDocument(
        String skillName,
        String skillContent,
        SkillManifest manifest,
        boolean reportMissingManifest
    ) {
        List<SkillScanFinding> findings = new ArrayList<>();
        if (!FRONTMATTER_PATTERN.matcher(skillContent).find()) {
            findings.add(new SkillScanFinding("medium", "missing_frontmatter", "SKILL.md is missing YAML frontmatter"));
        }
        if (reportMissingManifest) {
            findings.add(new SkillScanFinding("high", "missing_manifest", "Skill manifest is required"));
        } else if (manifest != null && !manifest.name().equalsIgnoreCase(skillName)) {
            findings.add(new SkillScanFinding("medium", "manifest_name_mismatch", "Manifest name does not match skill directory"));
        }
        findings.addAll(riskClassifier.classify("SKILL.md", skillContent, manifest));
        return findings;
    }

    private void scanAdditionalFiles(Path skillDirectory, SkillManifest manifest, Map<String, SkillScanFinding> findings) throws IOException {
        try (Stream<Path> stream = Files.walk(skillDirectory)) {
            List<Path> files = stream
                .filter(Files::isRegularFile)
                .filter(path -> !path.equals(skillDirectory.resolve("SKILL.md")))
                .filter(path -> !path.equals(skillDirectory.resolve("manifest.json")))
                .toList();
            for (Path file : files) {
                Path relative = skillDirectory.relativize(file);
                if (!auditPolicy.shouldConsider(relative)) {
                    continue;
                }
                String content = readTextContent(file);
                if (content == null) {
                    addFinding(findings, new SkillScanFinding(
                        "high",
                        "unsupported_text_encoding",
                        relative.toString().replace('\\', '/') + ": file is not valid UTF-8 and could not be audited"
                    ));
                    continue;
                }
                if (!auditPolicy.shouldAudit(relative, content)) {
                    continue;
                }
                addFindings(findings, qualify(relative, riskClassifier.classify(relative.toString().replace('\\', '/'), content, manifest)));
            }
        }
    }

    private String readTextContent(Path file) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(Files.readAllBytes(file)))
                .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private List<SkillScanFinding> qualify(Path relative, List<SkillScanFinding> findings) {
        String prefix = relative.toString().replace('\\', '/');
        List<SkillScanFinding> qualified = new ArrayList<>(findings.size());
        for (SkillScanFinding finding : findings) {
            qualified.add(new SkillScanFinding(
                finding.severity(),
                finding.code(),
                prefix + ": " + finding.message()
            ));
        }
        return qualified;
    }

    private SkillScanReport report(String skillName, Path skillDirectory, Map<String, SkillScanFinding> findings) {
        return new SkillScanReport(skillName, skillDirectory, new ArrayList<>(findings.values()));
    }

    private void addFindings(Map<String, SkillScanFinding> findings, List<SkillScanFinding> additions) {
        for (SkillScanFinding finding : additions) {
            addFinding(findings, finding);
        }
    }

    private void addFinding(Map<String, SkillScanFinding> findings, SkillScanFinding finding) {
        findings.putIfAbsent(finding.code(), finding);
    }
}
