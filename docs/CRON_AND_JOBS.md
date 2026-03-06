# Cron Service & Job Store

## Components
- `com.jclaw.cron.CronService`: schedules named jobs, persists to JSON store.
- `CronJob`: record containing name, command, enable flag, schedule, priority, etc.
- Storage: JSON file path provided to constructor (e.g., `<workspace>/cron/jobs.json`).

## Persistence
- Jobs are written to the store on add/update. Tests use temp dirs; prod should use writable path with backups.
- File format: JSON array of jobs (fields match `CronJob`).

## Scheduling
- `addJob(...)` parameters (key ones):
  - `id` (String name)
  - `command` (string payload to execute)
  - `cronExpression` (Quartz-style string) OR `everySeconds` (long); both null is invalid.
  - `enabled` (boolean)
  - `priority` (Integer) and other optional metadata
- Invalid cron strings throw `IllegalArgumentException` (covered by `CronServiceTargetedTest`).
- `everySeconds` jobs run on fixed-rate schedule.

## Execution
- Jobs executed via `JobHandler` callback supplied to service constructor.
- Handler returns String result; exceptions are logged; service keeps running.
- Shutdown: call `shutdown()` to stop scheduler; service adds a JVM shutdown hook in real use.

## ACL / Security
- `CronService` has access-control hooks; `NoAclCronService` test subclass skips ACL by using writable temp path. Ensure production instantiation enforces ACLs as required.

## Operational Tips
- Validate cron expressions before deployment; malformed expressions fail fast on add.
- Keep store path on durable disk; consider log rotation/backups.
- Monitor logs for missed runs or exceptions in handlers.
