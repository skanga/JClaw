package com.jclaw.cron;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

/**
 * Service for managing scheduled cron jobs
 */
public class CronService {
    private static final Logger log = LoggerFactory.getLogger(CronService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String storePath;
    private final JobHandler onJob;
    private final ConcurrentHashMap<String, CronJob> jobs;
    private final ScheduledExecutorService scheduler;
    private final ConcurrentHashMap<String, ScheduledFuture<?>> scheduledTasks;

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
        loadStore();
    }

    /**
     * Add a new cron job
     */
    public CronJob addJob(String name, String message, String command, boolean deliver,
                          Integer atSeconds, Integer everySeconds, String cronExpr,
                          boolean deleteAfterRun) {
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();

        Long atMs = atSeconds != null ? now + (atSeconds * 1000L) : null;
        Long everyMs = everySeconds != null ? everySeconds * 1000L : null;

        String kind = atMs != null ? "at" : (everyMs != null ? "every" : "cron");

        CronJob.CronSchedule schedule = new CronJob.CronSchedule(
            kind, atMs, everyMs, cronExpr, "UTC"
        );

        CronJob.CronPayload payload = new CronJob.CronPayload(
            "message", message, command, deliver, null, null
        );

        Long nextRunAtMs = atMs != null ? atMs : (everyMs != null ? now + everyMs : null);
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

    public void shutdown() {
        scheduler.shutdownNow();
    }

    private static record CronStore(int version, List<CronJob> jobs) {}
}
