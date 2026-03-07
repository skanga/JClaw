package com.jclaw.cli;

import com.jclaw.config.Config;
import com.jclaw.util.AuditVerifier;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

public final class AuditCommand {
    private AuditCommand() {}

    public static void run(String[] args) throws IOException {
        if (args.length < 2 || "--help".equals(args[1]) || "-h".equals(args[1])) {
            printHelp();
            return;
        }

        String subcommand = args[1].toLowerCase(Locale.ROOT);
        if (!"verify".equals(subcommand)) {
            throw new IllegalArgumentException("Unknown audit command: " + args[1]);
        }

        Path auditPath = resolveAuditPath(args);
        AuditVerifier.VerificationSummary summary = new AuditVerifier().verify(auditPath);
        if (summary.valid()) {
            System.out.println("Audit log verified: " + summary.entriesChecked() + " entries checked");
            printSummary(summary);
            return;
        }

        String message = "Audit log verification failed: " + summary.entriesChecked() + " entries checked";
        System.out.println(message);
        printSummary(summary);
        for (String error : summary.errors()) {
            System.out.println("  " + error);
        }
        throw CliSecurityFailureException.reported(message);
    }

    private static Path resolveAuditPath(String[] args) throws IOException {
        if (args.length >= 3) {
            return Path.of(args[2]).toAbsolutePath().normalize();
        }
        Config config = CliUtils.loadConfigRequired();
        Path workspace = Path.of(config.workspacePath());
        String configured = config.audit() == null ? ".jclaw/tool-audit.jsonl" : config.audit().path();
        Path candidate = Path.of(configured);
        if (!candidate.isAbsolute()) {
            candidate = workspace.resolve(candidate);
        }
        return candidate.toAbsolutePath().normalize();
    }

    private static void printHelp() {
        System.out.println("audit verify [path]");
    }

    private static void printSummary(AuditVerifier.VerificationSummary summary) {
        if (!summary.eventTypes().isEmpty()) {
            System.out.println("Event types:");
            summary.eventTypes().forEach((key, value) -> System.out.println("  " + key + ": " + value));
        }
        if (!summary.tools().isEmpty()) {
            System.out.println("Tools:");
            summary.tools().forEach((key, value) -> System.out.println("  " + key + ": " + value));
        }
    }
}
