package com.jclaw.cron;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Represents a scheduled cron job
 */
public record CronJob(
    String id,
    String name,
    boolean enabled,
    CronSchedule schedule,
    CronPayload payload,
    CronJobState state,
    @JsonProperty("createdAtMs") long createdAtMs,
    @JsonProperty("updatedAtMs") long updatedAtMs,
    @JsonProperty("deleteAfterRun") boolean deleteAfterRun
) {
    public record CronSchedule(
        String kind,
        @JsonProperty("atMs") Long atMs,
        @JsonProperty("everyMs") Long everyMs,
        String expr,
        String tz
    ) {}

    public record CronPayload(
        String kind,
        String message,
        String command,
        boolean deliver,
        String channel,
        String to,
        java.util.Set<String> capabilities,
        String activeSkill
    ) {
        public CronPayload(String kind, String message, String command, boolean deliver, String channel, String to) {
            this(kind, message, command, deliver, channel, to, null, null);
        }
        public CronPayload {
            capabilities = capabilities == null ? null : java.util.Set.copyOf(capabilities);
        }
    }

    public record CronJobState(
        @JsonProperty("nextRunAtMs") Long nextRunAtMs,
        @JsonProperty("lastRunAtMs") Long lastRunAtMs,
        @JsonProperty("lastStatus") String lastStatus,
        @JsonProperty("lastError") String lastError
    ) {}
}
