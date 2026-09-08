package com.jclaw.cron;

import com.cronutils.model.Cron;
import com.cronutils.model.CronType;
import com.cronutils.model.definition.CronDefinitionBuilder;
import com.cronutils.model.time.ExecutionTime;
import com.cronutils.parser.CronParser;
import com.jclaw.util.JsonMappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileOwnerAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Locale;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Service for managing scheduled cron jobs
 */
public class CronService {
    private static final Logger log = LoggerFactory.getLogger(CronService.class);
    private static final ObjectMapper MAPPER = JsonMappers.json();
    private static final CronParser CRON_PARSER = new CronParser(
        CronDefinitionBuilder.instanceDefinitionFor(CronType.UNIX)
    );
    private static final long SHUTDOWN_TIMEOUT_SECONDS = 5L;
    private static final ConcurrentHashMap<Path, Object> STORE_LOCKS = new ConcurrentHashMap<>();

    private final Path storePath;
    private final Object storeLock;
    private final JobHandler onJob;
    private final ConcurrentHashMap<String, CronJob> jobs;
    private final ScheduledExecutorService scheduler;
    private final ConcurrentHashMap<String, ScheduledFuture<?>> scheduledTasks;
    private final Object lifecycleLock = new Object();
    private volatile boolean started = false;
    private volatile boolean storeLoaded = false;

    @FunctionalInterface
    public interface JobHandler {
        String handle(CronJob job) throws Exception;
    }

    public CronService(String storePath, JobHandler onJob) {
        this.storePath = Path.of(storePath).toAbsolutePath().normalize();
        this.storeLock = STORE_LOCKS.computeIfAbsent(this.storePath, p -> new Object());
        this.onJob = onJob;
        this.jobs = new ConcurrentHashMap<>();
        this.scheduler = new ScheduledThreadPoolExecutor(4);
        this.scheduledTasks = new ConcurrentHashMap<>();
        this.storeLoaded = false;
    }

    /**
     * Start the cron service - loads jobs and begins scheduling.
     * Can be called multiple times safely (idempotent).
     */
    public void start() {
        synchronized (lifecycleLock) {
            ensureStoreLoaded();
            if (started) {
                log.warn("CronService already started");
                return;
            }
            if (scheduler.isShutdown()) {
                throw new IllegalStateException("CronService cannot be restarted after shutdown");
            }

            started = true;
            for (CronJob job : jobs.values()) {
                scheduleJob(job);
            }
            log.info("CronService started with {} jobs", jobs.size());
        }
    }

    /**
     * Check if service is running
     */
    public boolean isRunning() {
        return started;
    }

    /**
     * Add a new cron job
     */
    public CronJob addJob(String name, String message, String command, boolean deliver,
                          Integer atSeconds, Integer everySeconds, String cronExpr,
                          boolean deleteAfterRun) {
        return addJob(name, message, command, deliver, null, null, atSeconds, everySeconds, cronExpr, deleteAfterRun);
    }

    /**
     * Add a new cron job with optional delivery routing metadata
     */
    public CronJob addJob(String name, String message, String command, boolean deliver,
                          String channel, String to, Integer atSeconds,
                          Integer everySeconds, String cronExpr,
                          boolean deleteAfterRun) {
        return addJob(name, message, command, deliver, channel, to, atSeconds, everySeconds, cronExpr, deleteAfterRun, null, null);
    }

    public CronJob addJob(String name, String message, String command, boolean deliver,
                         String channel, String to, Integer atSeconds, Integer everySeconds, String cronExpr,
                         boolean deleteAfterRun, java.util.Set<String> capabilities, String activeSkill) {
        ensureStoreLoaded();
        synchronized (lifecycleLock) {
            String id = UUID.randomUUID().toString();
            long now = System.currentTimeMillis();

            if (atSeconds != null && atSeconds < 0) {
                throw new IllegalArgumentException("at_seconds must be >= 0");
            }
            if (everySeconds != null && everySeconds <= 0) {
                throw new IllegalArgumentException("every_seconds must be > 0");
            }

            Long atMs = atSeconds != null ? now + (atSeconds * 1000L) : null;
            Long everyMs = everySeconds != null ? everySeconds * 1000L : null;
            boolean hasCronExpr = cronExpr != null && !cronExpr.isBlank();
            // Exactly one scheduling strategy is valid for a job:
            // a one-shot absolute timestamp, a periodic interval, or a cron expression.
            int scheduleCount = (atMs != null ? 1 : 0)
                + (everyMs != null ? 1 : 0)
                + (hasCronExpr ? 1 : 0);

            if (scheduleCount == 0) {
                throw new IllegalArgumentException("one of at_seconds, every_seconds, cron_expr is required");
            }
            if (scheduleCount > 1) {
                throw new IllegalArgumentException("only one of at_seconds, every_seconds, cron_expr is allowed");
            }

            String resolvedCronExpr = hasCronExpr ? cronExpr : null;
            String kind;
            if (atMs != null) {
                kind = "at";
            } else if (everyMs != null) {
                kind = "every";
            } else {
                kind = "cron";
            }

            CronJob.CronSchedule schedule = new CronJob.CronSchedule(
                kind, atMs, everyMs, resolvedCronExpr, "UTC"
            );
            String payloadKind = (command != null && !command.isBlank()) ? "command" : "message";
            CronJob.CronPayload payload = new CronJob.CronPayload(
                payloadKind, message, command, deliver, channel, to, capabilities, activeSkill
            );
            boolean effectiveDeleteAfterRun = "at".equals(kind) && deleteAfterRun;

            // Persist an initial next-run timestamp so that restart/reload paths can schedule work
            // deterministically without re-evaluating intent.
            Long nextRunAtMs;
            if (atMs != null) {
                nextRunAtMs = atMs;
            } else if (everyMs != null) {
                nextRunAtMs = now + everyMs;
            } else {
                nextRunAtMs = calculateNextCronExecution(resolvedCronExpr, now, schedule.tz());
                if (nextRunAtMs == null) {
                    throw new IllegalArgumentException("cron_expr is invalid or has no next run");
                }
            }

            CronJob.CronJobState state = new CronJob.CronJobState(
                nextRunAtMs, null, null, null
            );

            CronJob job = new CronJob(
                id, name, true, schedule, payload, state,
                now, now, effectiveDeleteAfterRun
            );

            jobs.put(id, job);
            scheduleJob(job);
            saveStore();
            return job;
        }
    }

    /**
     * List all jobs
     */
    public List<CronJob> listJobs() {
        ensureStoreLoaded();
        return Collections.unmodifiableList(new ArrayList<>(jobs.values()));
    }

    /**
     * Remove a job by ID
     */
    public boolean removeJob(String jobId) {
        ensureStoreLoaded();
        synchronized (lifecycleLock) {
            CronJob removed = jobs.remove(jobId);
            if (removed != null) {
                cancelScheduledTask(jobId);
                saveStore();
                return true;
            }
            return false;
        }
    }

    /**
     * Enable/disable a job
     */
    public boolean setJobEnabled(String jobId, boolean enabled) {
        ensureStoreLoaded();
        synchronized (lifecycleLock) {
            CronJob job = jobs.get(jobId);
            if (job == null) {
                return false;
            }

            CronJob updated = new CronJob(
                job.id(), job.name(), enabled, job.schedule(), job.payload(),
                job.state(), job.createdAtMs(), System.currentTimeMillis(), job.deleteAfterRun()
            );

            jobs.put(jobId, updated);
            if (enabled) {
                scheduleJob(updated);
            } else {
                cancelScheduledTask(jobId);
            }

            saveStore();
            return true;
        }
    }

    /**
     * Schedule a job for execution
     */
    private void scheduleJob(CronJob job) {
        if (!job.enabled()) {
            return;
        }
        if (!started || scheduler.isShutdown()) {
            log.debug("Service not started, job {} will be scheduled on start()", job.id());
            return;
        }

        cancelScheduledTask(job.id());
        Long nextRun = job.state().nextRunAtMs();
        if (nextRun == null) {
            return;
        }
        if (shouldSkipOneShotExecutionAfterRun(job)) {
            return;
        }

        long now = System.currentTimeMillis();
        long delay = Math.max(0, nextRun - now);
        try {
            if ("at".equals(job.schedule().kind())) {
                ScheduledFuture<?> future = scheduler.schedule(
                    () -> executeJob(job),
                    delay,
                    TimeUnit.MILLISECONDS
                );
                scheduledTasks.put(job.id(), future);
            } else if ("every".equals(job.schedule().kind()) && job.schedule().everyMs() != null) {
                ScheduledFuture<?> future = scheduler.scheduleAtFixedRate(
                    () -> executeJob(job),
                    delay,
                    job.schedule().everyMs(),
                    TimeUnit.MILLISECONDS
                );
                scheduledTasks.put(job.id(), future);
            } else if ("cron".equals(job.schedule().kind()) && job.schedule().expr() != null) {
                ScheduledFuture<?> future = scheduler.schedule(
                    () -> executeJob(job),
                    delay,
                    TimeUnit.MILLISECONDS
                );
                scheduledTasks.put(job.id(), future);
            }
        } catch (RejectedExecutionException e) {
            log.warn("CronService scheduler rejected scheduling for job {}", job.id(), e);
        }
    }

    private Long calculateNextCronExecution(String cronExpr, long fromMs, String timezone) {
        try {
            Cron cron = CRON_PARSER.parse(cronExpr);
            ExecutionTime executionTime = ExecutionTime.forCron(cron);
            ZoneId zoneId = timezone != null ? ZoneId.of(timezone) : ZoneId.of("UTC");
            ZonedDateTime from = ZonedDateTime.ofInstant(
                Instant.ofEpochMilli(fromMs),
                zoneId
            );

            Optional<ZonedDateTime> nextExecution = executionTime.nextExecution(from);
            if (nextExecution.isPresent()) {
                return nextExecution.get().toInstant().toEpochMilli();
            }
            log.warn("No next execution found for cron: {}", cronExpr);
            return null;
        } catch (Exception e) {
            log.error("Failed to parse cron expression: {}", cronExpr, e);
            return null;
        }
    }

    private void executeJob(CronJob job) {
        ensureStoreLoaded();
        if (!started || scheduler.isShutdown()) {
            return;
        }
        boolean shouldDeleteAfterRun = "at".equals(job.schedule().kind());
        try {
            String result = onJob.handle(job);
            log.info("Job {} executed: {}", job.id(), result);

            if (shouldDeleteAfterRun) {
                removeJob(job.id());
            } else {
                updateJobState(job.id(), System.currentTimeMillis(), "success", null);
            }
        } catch (Exception e) {
            log.error("Job {} failed", job.id(), e);
            if (shouldDeleteAfterRun) {
                removeJob(job.id());
            } else {
                updateJobState(job.id(), System.currentTimeMillis(), "error", e.getMessage());
            }
        }
    }

    private boolean shouldSkipOneShotExecutionAfterRun(CronJob job) {
        return "at".equals(job.schedule().kind())
            && job.state() != null
            && job.state().lastRunAtMs() != null;
    }

    private void updateJobState(String jobId, long lastRunAtMs, String status, String error) {
        ensureStoreLoaded();
        synchronized (lifecycleLock) {
            CronJob job = jobs.get(jobId);
            if (job == null) {
                return;
            }

            Long nextRunAtMs = null;
            if ("every".equals(job.schedule().kind()) && job.schedule().everyMs() != null) {
                nextRunAtMs = lastRunAtMs + job.schedule().everyMs();
            } else if ("cron".equals(job.schedule().kind()) && job.schedule().expr() != null) {
                nextRunAtMs = calculateNextCronExecution(
                    job.schedule().expr(),
                    lastRunAtMs,
                    job.schedule().tz()
                );
            }

            // For recurring jobs recalculate the next execution window after each run.
            // For one-shot jobs, keep nextRunAtMs null and allow removal path to handle completion.
            CronJob.CronJobState newState = new CronJob.CronJobState(
                nextRunAtMs, lastRunAtMs, status, error
            );
            CronJob updated = new CronJob(
                job.id(), job.name(), job.enabled(), job.schedule(), job.payload(),
                newState, job.createdAtMs(), System.currentTimeMillis(), job.deleteAfterRun()
            );

            jobs.put(jobId, updated);
            saveStore();

            if ("cron".equals(job.schedule().kind()) && nextRunAtMs != null) {
                scheduleJob(updated);
            }
        }
    }

    private void ensureStoreLoaded() {
        if (storeLoaded) {
            return;
        }
        synchronized (lifecycleLock) {
            if (!storeLoaded) {
                loadStore(false);
                storeLoaded = true;
            }
        }
    }

    private void cancelScheduledTask(String jobId) {
        ScheduledFuture<?> future = scheduledTasks.remove(jobId);
        if (future != null) {
            future.cancel(false);
        }
    }

    private void cancelAllScheduledTasks() {
        for (ScheduledFuture<?> future : scheduledTasks.values()) {
            future.cancel(false);
        }
        scheduledTasks.clear();
    }

    private List<CronJob> readStore() {
        if (!Files.exists(storePath)) {
            return List.of();
        }

        synchronized (storeLock) {
            try {
                String json = Files.readString(storePath);
                CronStore store = MAPPER.readValue(json, CronStore.class);
                if (store.jobs() == null) {
                    return List.of();
                }
                return new ArrayList<>(store.jobs());
            } catch (IOException e) {
                log.error("Failed to load cron store", e);
                return List.of();
            }
        }
    }

    private void loadStore(boolean scheduleLoadedJobs) {
        List<CronJob> loadedJobs = readStore();
        synchronized (lifecycleLock) {
            jobs.clear();
            cancelAllScheduledTasks();
            for (CronJob job : loadedJobs) {
                jobs.put(job.id(), job);
                if (scheduleLoadedJobs) {
                    scheduleJob(job);
                }
            }
        }
    }

    private void saveStore() {
        List<CronJob> snapshot = new ArrayList<>(jobs.values());
        CronStore store = new CronStore(1, snapshot);

        String json;
        try {
            json = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(store);
        } catch (IOException e) {
            log.error("Failed to serialize cron store", e);
            return;
        }

        Path parent = storePath.getParent();
        Path tempFile = Path.of(storePath + ".tmp");

        synchronized (storeLock) {
            try {
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(
                    tempFile,
                    json,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
                );
                hardenPermissions(tempFile);
                try {
                    Files.move(
                        tempFile,
                        storePath,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                    );
                } catch (IOException e) {
                    log.debug("ATOMIC_MOVE not supported, falling back to regular move");
                    Files.move(tempFile, storePath, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException e) {
                log.error("Failed to save cron store", e);
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException cleanupErr) {
                    log.warn("Failed to cleanup cron temp file {}", tempFile, cleanupErr);
                }
            }
        }
    }

    private void hardenPermissions(Path path) {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        try {
            if (osName.contains("win")) {
                hardenWindowsPermissions(path);
            } else {
                hardenPosixPermissions(path);
            }
        } catch (Exception e) {
            log.warn("Failed to harden cron store permissions for {}. Continuing with filesystem defaults.", path, e);
        }
    }

    private void hardenPosixPermissions(Path path) throws IOException {
        Files.setPosixFilePermissions(
            path,
            Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE
            )
        );
    }

    private void hardenWindowsPermissions(Path path) throws IOException {
        AclFileAttributeView aclFileAttributeView = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (aclFileAttributeView == null) {
            throw new IOException("ACL attributes are unavailable for " + path);
        }

        FileOwnerAttributeView ownerAttributeView = Files.getFileAttributeView(path, FileOwnerAttributeView.class);
        if (ownerAttributeView == null) {
            throw new IOException("Owner attributes are unavailable for " + path);
        }
        UserPrincipal owner = ownerAttributeView.getOwner();
        if (owner == null) {
            throw new IOException("File owner is unavailable for " + path);
        }

        UserPrincipalLookupService lookupService = path.getFileSystem().getUserPrincipalLookupService();
        UserPrincipal everyone = null;
        for (String principal : Set.of("Everyone", "everyone", "BUILTIN\\Everyone")) {
            try {
                everyone = lookupService.lookupPrincipalByName(principal);
                break;
            } catch (IOException ignored) {
                // Try alternate principal aliases.
            }
        }

        java.util.List<AclEntry> acl = new ArrayList<>();
        acl.add(
            AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .build()
        );
        if (everyone != null) {
            acl.add(
                AclEntry.newBuilder()
                    .setType(AclEntryType.DENY)
                    .setPrincipal(everyone)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .build()
            );
        } else {
            throw new IOException("Unable to resolve Everyone principal for " + path);
        }

        aclFileAttributeView.setAcl(acl);
    }

    /**
     * Stop the cron service - cancels all scheduled tasks and shuts down scheduler.
     */
    public void shutdown() {
        synchronized (lifecycleLock) {
            if (started && !scheduler.isShutdown()) {
                cancelAllScheduledTasks();
                started = false;
            } else if (!started && scheduler.isShutdown()) {
                return;
            } else if (!started && !scheduler.isShutdown()) {
                started = false;
            }

            if (scheduler.isShutdown()) {
                return;
            }
            scheduler.shutdown();
        }

        try {
            if (!scheduler.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                scheduler.shutdownNow();
                if (!scheduler.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    log.warn("CronService did not terminate gracefully");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            scheduler.shutdownNow();
        } finally {
            log.info("CronService stopped");
        }
    }

    private record CronStore(int version, List<CronJob> jobs) {}
}
