package com.jclaw.cli;

import com.jclaw.agent.CandidateMemoryItem;
import com.jclaw.agent.CandidateMemoryStore;
import com.jclaw.agent.StructuredMemoryItem;
import com.jclaw.agent.StructuredMemoryStore;
import com.jclaw.config.Config;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

public final class MemoryCommand {
    private MemoryCommand() {}

    public static void run(String[] args) throws IOException {
        run(args, java.time.Clock.systemUTC());
    }

    static void run(String[] args, java.time.Clock clock) throws IOException {
        if (args.length < 2 || "--help".equals(args[1]) || "-h".equals(args[1])) {
            printHelp();
            return;
        }

        String subcommand = args[1].toLowerCase(Locale.ROOT);
        switch (subcommand) {
            case "candidates" -> listCandidates(resolveWorkspace(args, 2), clock);
            case "cleanup" -> cleanup(resolveWorkspace(args, 2), clock);
            case "explain" -> explain(resolveWorkspace(args, 3), requireId(args, 2));
            case "forget" -> forget(resolveWorkspace(args, 3), requireId(args, 2));
            default -> throw new IllegalArgumentException("Unknown memory command: " + args[1]);
        }
    }

    static void listCandidates(Path workspace) throws IOException {
        listCandidates(workspace, java.time.Clock.systemUTC());
    }

    private static void listCandidates(Path workspace, java.time.Clock clock) throws IOException {
        CandidateMemoryStore store = new CandidateMemoryStore(workspace.toString());
        store.removeExpired(clock.instant());
        List<CandidateMemoryItem> candidates = store.list(100);
        if (candidates.isEmpty()) {
            System.out.println("No candidate memories.");
            return;
        }
        System.out.println("Candidate memories:");
        for (CandidateMemoryItem item : candidates) {
            System.out.println("  " + item.id() + " [" + item.category() + "] " + item.content());
        }
    }

    static void cleanup(Path workspace) throws IOException {
        cleanup(workspace, java.time.Clock.systemUTC());
    }

    private static void cleanup(Path workspace, java.time.Clock clock) throws IOException {
        CandidateMemoryStore store = new CandidateMemoryStore(workspace.toString());
        int removed = store.removeExpired(clock.instant());
        System.out.println("Removed expired candidate memories: " + removed);
    }

    static void explain(Path workspace, String id) throws IOException {
        CandidateMemoryStore candidateStore = new CandidateMemoryStore(workspace.toString());
        CandidateMemoryItem candidate = candidateStore.findById(id);
        if (candidate != null) {
            System.out.println("Candidate memory: " + candidate.id());
            System.out.println("  category: " + candidate.category());
            System.out.println("  content: " + candidate.content());
            System.out.println("  reason: " + candidate.reason());
            System.out.println("  capture_mode: " + candidate.captureMode());
            System.out.println("  source_session: " + candidate.sourceSession());
            System.out.println("  promotion_count: " + candidate.promotionCount());
            return;
        }

        StructuredMemoryStore durableStore = new StructuredMemoryStore(workspace.toString());
        StructuredMemoryItem durable = durableStore.findById(id);
        if (durable != null) {
            System.out.println("Durable memory: " + durable.id());
            System.out.println("  category: " + durable.category());
            System.out.println("  content: " + durable.content());
            System.out.println("  salience: " + durable.salience());
            return;
        }

        System.out.println("Memory not found: " + id);
    }

    static void forget(Path workspace, String id) throws IOException {
        CandidateMemoryStore candidateStore = new CandidateMemoryStore(workspace.toString());
        if (candidateStore.findById(id) != null) {
            candidateStore.remove(id);
            System.out.println("Forgot candidate memory: " + id);
            return;
        }

        StructuredMemoryStore durableStore = new StructuredMemoryStore(workspace.toString());
        if (durableStore.findById(id) != null) {
            durableStore.remove(id);
            System.out.println("Forgot durable memory: " + id);
            return;
        }

        System.out.println("Memory not found: " + id);
    }

    private static String requireId(String[] args, int index) {
        if (args.length <= index || args[index] == null || args[index].isBlank()) {
            throw new IllegalArgumentException("memory id is required");
        }
        return args[index];
    }

    private static Path resolveWorkspace(String[] args, int workspaceArgIndex) throws IOException {
        if (args.length > workspaceArgIndex) {
            return Path.of(args[workspaceArgIndex]).toAbsolutePath().normalize();
        }
        Config config = CliUtils.loadConfigRequired();
        return Path.of(config.workspacePath()).toAbsolutePath().normalize();
    }

    private static void printHelp() {
        System.out.println("memory candidates [workspace]");
        System.out.println("memory cleanup [workspace]");
        System.out.println("memory explain <id> [workspace]");
        System.out.println("memory forget <id> [workspace]");
    }
}
