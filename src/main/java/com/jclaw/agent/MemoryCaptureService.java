package com.jclaw.agent;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

public class MemoryCaptureService {
    private final StructuredMemoryStore store;
    private final CandidateMemoryStore candidateStore;
    private final MemoryClassifier classifier;
    private final MemoryPromotionPolicy promotionPolicy;
    private final java.time.Clock clock;
    private final Object memoryLock;

    public MemoryCaptureService(StructuredMemoryStore store) {
        this(store, store.workspacePath(), new MemoryClassifier(), new MemoryPromotionPolicy(2));
    }

    MemoryCaptureService(
        StructuredMemoryStore store,
        String workspace,
        MemoryClassifier classifier,
        MemoryPromotionPolicy promotionPolicy
    ) {
        this(store, workspace, classifier, promotionPolicy, java.time.Clock.systemUTC());
    }

    MemoryCaptureService(StructuredMemoryStore store, String workspace, MemoryClassifier classifier,
                         MemoryPromotionPolicy promotionPolicy, java.time.Clock clock) {
        this.clock = java.util.Objects.requireNonNull(clock);
        this.memoryLock = MemoryFiles.lock(Path.of(workspace));
        this.store = store;
        this.candidateStore = new CandidateMemoryStore(workspace);
        this.classifier = classifier;
        this.promotionPolicy = promotionPolicy;
    }

    public void capture(String category, String content, double salience, List<String> tags) throws IOException {
        synchronized (memoryLock) { captureLocked(category, content, salience, tags); }
    }

    private void captureLocked(String category, String content, double salience, List<String> tags) throws IOException {
        if (content == null || content.isBlank()) {
            return;
        }
        String normalizedCategory = category == null || category.isBlank() ? "general" : category.trim();
        String normalizedContent = content.trim();
        String id = buildId(normalizedCategory, normalizedContent);
        StructuredMemoryItem stored = store.findById(id);
        if (stored != null) {
            if (!id.equals(buildId(stored.category(), stored.content()))) throw new IOException("Stored memory identity does not match its hash ID");
            return;
        }
        // Legacy IDs are lossy; retain them only after comparing complete identities.
        for (StructuredMemoryItem existing : store.itemsByCategory(normalizedCategory)) {
            if (id.equals(buildId(existing.category(), existing.content()))) return;
        }
        store.put(new StructuredMemoryItem(id, normalizedCategory, normalizedContent, salience, tags));
    }

    public boolean captureFromConversation(String userMessage, String assistantMessage) throws IOException {
        return captureFromConversation(userMessage, assistantMessage, "unknown");
    }

    public boolean captureFromConversation(String userMessage, String assistantMessage, String sourceSession) throws IOException {
        synchronized (memoryLock) { return captureConversationLocked(userMessage, assistantMessage, sourceSession); }
    }

    private boolean captureConversationLocked(String userMessage, String assistantMessage, String sourceSession) throws IOException {
        candidateStore.removeExpired(clock.instant());
        MemoryCaptureDecision decision = classifier.classify(userMessage, assistantMessage);
        if ("ignore".equals(decision.tier())) {
            return false;
        }
        String normalizedUser = userMessage.trim();
        List<String> tags = inferTags(normalizedUser, assistantMessage, decision);
        if ("candidate".equals(decision.tier())) {
            CandidateMemoryItem candidate = upsertCandidate(decision, normalizedUser, tags, sourceSession);
            if (promotionPolicy.shouldPromote(candidate)) {
                removeConflictingDurableItems(candidate.category(), candidate.content());
                capture(candidate.category(), candidate.content(), candidate.confidence(), candidate.tags());
                candidateStore.remove(candidate.id());
            }
            return true;
        }
        removeConflictingDurableItems(decision.category(), normalizedUser);
        capture(decision.category(), normalizedUser, decision.confidence(), tags);
        return true;
    }

    private String buildId(String category, String content) {
        return MemoryIdentity.id(category, content);
    }

    private List<String> inferTags(String userMessage, String assistantMessage, MemoryCaptureDecision decision) {
        List<String> tags = new java.util.ArrayList<>();
        String combined = ((userMessage == null ? "" : userMessage) + " " + (assistantMessage == null ? "" : assistantMessage))
            .toLowerCase(Locale.ROOT);
        if (decision != null && decision.category() != null && !"none".equals(decision.category())) {
            tags.add(decision.category());
        }
        if (combined.contains("prefer")) {
            tags.add("preference");
        }
        if (combined.contains("name") || combined.contains("call me")) {
            tags.add("identity");
        }
        if (combined.contains("remember")) {
            tags.add("memory");
        }
        if (tags.isEmpty()) {
            tags.add("conversation");
        }
        return tags;
    }

    private CandidateMemoryItem buildCandidate(
        MemoryCaptureDecision decision,
        String content,
        List<String> tags,
        String sourceSession
    ) {
        Instant now = clock.instant();
        String createdAt = now.toString();
        return new CandidateMemoryItem(
            buildId(decision.category(), content),
            decision.category(),
            content,
            decision.confidence(),
            decision.reason(),
            decision.captureMode(),
            sourceSession == null || sourceSession.isBlank() ? "unknown" : sourceSession,
            createdAt,
            createdAt,
            now.plus(14, ChronoUnit.DAYS).toString(),
            1,
            tags
        );
    }

    private CandidateMemoryItem upsertCandidate(
        MemoryCaptureDecision decision,
        String content,
        List<String> tags,
        String sourceSession
    ) throws IOException {
        String identity = buildId(decision.category(), content);
        CandidateMemoryItem existing = candidateStore.findById(identity);
        if (existing != null && !identity.equals(buildId(existing.category(), existing.content())))
            throw new IOException("Stored candidate identity does not match its hash ID");
        if (existing == null) {
            for (CandidateMemoryItem candidate : candidateStore.list(Integer.MAX_VALUE)) {
                if (identity.equals(buildId(candidate.category(), candidate.content()))) { existing = candidate; break; }
            }
        }
        if (existing == null) {
            CandidateMemoryItem created = buildCandidate(decision, content, tags, sourceSession);
            candidateStore.put(created);
            return created;
        }

        Instant now = clock.instant();
        CandidateMemoryItem updated = new CandidateMemoryItem(
            existing.id(),
            existing.category(),
            existing.content(),
            Math.max(existing.confidence(), decision.confidence()),
            existing.reason(),
            existing.captureMode(),
            sourceSession == null || sourceSession.isBlank() ? existing.sourceSession() : sourceSession,
            existing.createdAt(),
            now.toString(),
            now.plus(14, ChronoUnit.DAYS).toString(),
            existing.promotionCount() + 1,
            existing.tags().isEmpty() ? tags : existing.tags()
        );
        candidateStore.put(updated);
        return updated;
    }

    private void removeConflictingDurableItems(String category, String content) throws IOException {
        List<String> conflictingIds = promotionPolicy.findConflictingDurableIds(store.itemsByCategory(category), category, content);
        for (String conflictingId : conflictingIds) {
            store.remove(conflictingId);
        }
    }

}
