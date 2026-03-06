# Testing Guide

## Running the Suite
- Command: `mvn -q test`
- Requires network access to Maven Central (unless artifacts cached).
- Tests are JUnit 5; some use MockWebServer (from OkHttp) and local `HttpServer`.

## Notable Tests & Expectations
- Providers:
  - `ProviderFactoryTest` – verifies proxy wiring for providers; uses reflection to locate OkHttp client.
- HTTP client:
  - `OkHttpRequestExecutorTest` – exercises GET/POST and call timeout via MockWebServer.
- Skills:
  - `SkillInstallerTest` – spins up local `HttpServer`; ensure ports available.
- Channels:
  - Telegram/WhatsApp tests mock clients and proxy config where applicable.
- Cron:
  - `CronServiceTargetedTest` – invalid cron expression expected to throw; logs silenced inside test.
- ChannelManager:
  - `ChannelManagerIntegrationTest` – throws `InterruptedException` by design; logs silenced; interrupt flag must be restored.

## Flakiness Considerations
- Tests with time-based waits (CronService) use short sleeps; rerun if host is under heavy load.
- Call-timeout test relies on MockWebServer; should be stable.

## Adding New Tests
- Prefer MockWebServer for HTTP interactions; reuse shared OkHttp pool when feasible.
- Keep response bodies under 2 MB to align with production caps.
- Silence expected noisy logs locally using per-test logger level changes (pattern in Cron/ChannelManager tests).

## Offline / CI Notes
- If CI is offline, pre-seed Maven repo or use cached deps; suite otherwise assumes internet to resolve Maven artifacts.
