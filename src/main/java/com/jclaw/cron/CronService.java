package com.jclaw.cron;

import com.cronutils.model.Cron;
import com.cronutils.model.CronType;
import com.cronutils.model.definition.CronDefinitionBuilder;
import com.cronutils.model.time.ExecutionTime;
import com.cronutils.parser.CronParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;

/**
 * Service for managing scheduled cron jobs
 */
public class CronService {
    private static final Logger log = LoggerFactory.getLogger(CronService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final CronParser CRON_PARSER = new CronParser(
        CronDefinitionBuilder.instanceDefinitionFor(CronType.UNIX)
    );

    private final String storePath;
    private final JobHandler onJob;
    private final ConcurrentHashMap<String, CronJob> jobs;
    private final ScheduledExecutorService scheduler;
    private final ConcurrentHashMap<String, ScheduledFuture<?>> scheduledTasks;
    private volatile boolean started = false;

    @FunctionalInterface
    public interface JobHandler {
        String handle(CronJob job) throws Exception;
    }

    public CronService(String storePath, JobHandler onJob) {
        this.storePath = storePath;
        this.onJob = onJob;
        this.jobs = new ConcurrentHashMap<>();
        this.scheduler = Executors.newScheduledThreadPool(4);
        this.scheduledTasks = new ConcurrentHashMap<>();
        // Load persisted jobs immediately so CLI management commands work without start().
        loadStore();
    }

    /**
     * Start the cron service - loads jobs and begins scheduling.
     * Can be called multiple times safely (idempotent).
     */
    public void start() {
        if (started) {
            log.warn("CronService already started");
            return;
        }

        started = true;
        loadStore();  // Load jobs from storage and schedule enabled jobs.
        log.info("CronService started with {} jobs", jobs.size());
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
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();

        Long atMs = atSeconds != null ? now + (atSeconds * 1000L) : null;
        Long everyMs = everySeconds != null ? everySeconds * 1000L : null;

        String kind = atMs != null ? "at" : (everyMs != null ? "every" : "cron");

        CronJob.CronSchedule schedule = new CronJob.CronSchedule(
            kind, atMs, everyMs, cronExpr, "UTC"
        );

        String payloadKind = (command != null && !command.isBlank()) ? "command" : "message";
        CronJob.CronPayload payload = new CronJob.CronPayload(
            payloadKind, message, command, deliver, channel, to
        );

        Long nextRunAtMs;
        if (atMs != null) {
            nextRunAtMs = atMs;
        } else if (everyMs != null) {
            nextRunAtMs = now + everyMs;
        } else if (cronExpr != null) {
            nextRunAtMs = calculateNextCronExecution(cronExpr, now, schedule.tz());
        } else {
            nextRunAtMs = null;
        }

        CronJob.CronJobState state = new CronJob.CronJobState(
            nextRunAtMs, null, null, null
        );

        CronJob job = new CronJob(
            id, name, true, schedule, payload, state,
            now, now, deleteAfterRun
        );

        jobs.put(id, job);
        scheduleJob(job);
        saveStore();

        return job;
    }

    /**
     * List all jobs
     */
    public List<CronJob> listJobs() {
        return new ArrayList<>(jobs.values());
    }

    /**
     * Remove a job by ID
     */
    public boolean removeJob(String jobId) {
        CronJob removed = jobs.remove(jobId);
        if (removed != null) {
            cancelScheduledTask(jobId);
            saveStore();
            return true;
        }
        return false;
    }

    /**
     * Enable/disable a job
     */
    public boolean setJobEnabled(String jobId, boolean enabled) {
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

    /**
     * Schedule a job for execution
     */
    private void scheduleJob(CronJob job) {
        if (!job.enabled()) {
            return;
        }

        if (!started) {
            log.debug("Service not started, job {} will be scheduled on start()", job.id());
            return;
        }

        cancelScheduledTask(job.id()); // Cancel existing if any

        long now = System.currentTimeMillis();
        Long nextRun = job.state().nextRunAtMs();

        if (nextRun == null) {
            return;
        }

        long delay = Math.max(0, nextRun - now);

        if ("at".equals(job.schedule().kind())) {
            // One-time execution
            ScheduledFuture<?> future = scheduler.schedule(
                () -> executeJob(job),
                delay,
                TimeUnit.MILLISECONDS
            );
            scheduledTasks.put(job.id(), future);
        } else if ("every".equals(job.schedule().kind()) && job.schedule().everyMs() != null) {
            // Recurring execution
            ScheduledFuture<?> future = scheduler.scheduleAtFixedRate(
                () -> executeJob(job),
                delay,
                job.schedule().everyMs(),
                TimeUnit.MILLISECONDS
            );
            scheduledTasks.put(job.id(), future);
        } else if ("cron".equals(job.schedule().kind()) && job.schedule().expr() != null) {
            // Cron expression - schedule next execution
            ScheduledFuture<?> future = scheduler.schedule(
                () -> executeJob(job),
                delay,
                TimeUnit.MILLISECONDS
            );
            scheduledTasks.put(job.id(), future);
        }
    }

    /**
     * Calculate next execution time from cron expression
     */
    private Long calculateNextCronExecution(String cronExpr, long fromMs, String timezone) {
        try {
            Cron cron = CRON_PARSER.parse(cronExpr);
            ExecutionTime executionTime = ExecutionTime.forCron(cron);

            ZoneId zoneId = timezone != null ? ZoneId.of(timezone) : ZoneId.of("UTC");
            ZonedDateTime from = ZonedDateTime.ofInstant(
                java.time.Instant.ofEpochMilli(fromMs),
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

    /**
     * Execute a job
     */
    private void executeJob(CronJob job) {
        try {
            String result = onJob.handle(job);
            log.info("Job {} executed: {}", job.id(), result);

            if (job.deleteAfterRun()) {
                removeJob(job.id());
            } else {
                // Update state
                updateJobState(job.id(), System.currentTimeMillis(), "success", null);
            }
        } catch (Exception e) {
            log.error("Job {} failed", job.id(), e);
            updateJobState(job.id(), System.currentTimeMillis(), "error", e.getMessage());
        }
    }

    private void updateJobState(String jobId, long lastRunAtMs, String status, String error) {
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

        CronJob.CronJobState newState = new CronJob.CronJobState(
            nextRunAtMs, lastRunAtMs, status, error
        );

        CronJob updated = new CronJob(
            job.id(), job.name(), job.enabled(), job.schedule(), job.payload(),
            newState, job.createdAtMs(), System.currentTimeMillis(), job.deleteAfterRun()
        );

        jobs.put(jobId, updated);
        saveStore();

        // Reschedule cron jobs for next execution
        if ("cron".equals(job.schedule().kind()) && nextRunAtMs != null) {
            scheduleJob(updated);
        }
    }

    private void cancelScheduledTask(String jobId) {
        ScheduledFuture<?> future = scheduledTasks.remove(jobId);
        if (future != null) {
            future.cancel(false);
        }
    }

    /**
     * Load jobs from disk
     */
    private void loadStore() {
        Path path = Path.of(storePath);
        jobs.clear();
        if (!Files.exists(path)) {
            return;
        }

        try {
            String json = Files.readString(path);
            CronStore store = MAPPER.readValue(json, CronStore.class);
            if (store.jobs != null) {
                for (CronJob job : store.jobs) {
                    jobs.put(job.id(), job);
                    if (job.enabled()) {
                        scheduleJob(job);
                    }
                }
            }
        } catch (IOException e) {
            log.error("Failed to load cron store", e);
        }
    }

    /**
     * Save jobs to disk
     */
    private void saveStore() {
        try {
            CronStore store = new CronStore(1, new ArrayList<>(jobs.values()));
            String json = MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(store);
            Files.createDirectories(Path.of(storePath).getParent());
            Files.writeString(Path.of(storePath), json);
        } catch (IOException e) {
            log.error("Failed to save cron store", e);
        }
    }

    /**
     * Stop the cron service - cancels all scheduled tasks and shuts down scheduler.
     */
    public void shutdown() {
        if (!started) {
            log.debug("CronService not started, nothing to shutdown");
            return;
        }

        // Cancel all scheduled tasks
        for (ScheduledFuture<?> future : scheduledTasks.values()) {
            future.cancel(false);
        }
        scheduledTasks.clear();

        // Shutdown scheduler
        scheduler.shutdownNow();
        started = false;
        log.info("CronService stopped");
    }

    private record CronStore(int version, List<CronJob> jobs) {}
}
