# Operations & Deployment Guide

## Runtime Configuration
- HTTP/WS gateway:
  - Require API key on public binds; enable TLS with keystore path/password; disable only for trusted internal nets.
  - Size caps: ~2 MB bodies/messages; origin/CORS blocked by default.
  - Rate limits: default 60 req / 60s per client on public hosts.
- Providers:
  - Set `providers.<name>.api_key`, optional `api_base`, `proxy`, `model`, `max_tokens`, `temperature`.
  - Proxies support http/https/socks; shared OkHttp transport handles them.
- Channels:
  - `config.telegram.token`, optional `config.telegram.proxy`.
  - `config.whatsapp.bridgeUrl`, allowlist per channel.
- Media: `MediaContract.MAX_MEDIA_FILE_BYTES` governs downloads/uploads.
- Paths: cron store, skills workspace, temp dirs must be writable.

## Networking & Pools
- Single OkHttp pool shared; defaults 30s connect, 60s read, 120s call, 2 MB cap.
- To override per component, use builders derived from `OkHttpClients.pooledBuilder()`; avoid creating new pools.

## Logging
- Uses SLF4J/logback. Tests silence expected exception logs in some cases; production logs remain.
- Consider enabling access/audit logs (gateway/tool execution) as described in SECURITY_FEATURES.md.

## Health & Shutdown
- CronService and tool/network executors register JVM shutdown hooks; ensure clean shutdown by calling `shutdown()` on services on exit.
- WebSockets (WhatsApp) and executors stop on channel stop; monitor logs for reconnect loops.

## Deployment Checklist
- Set provider API keys and gateway API key.
- Configure TLS if binding to public interfaces.
- Verify proxy settings if required by network policy.
- Ensure writable dirs:
  - `<workspace>/cron/jobs.json` (or configured path)
  - `<workspace>/skills/`
  - Temp dir for media downloads (`java.io.tmpdir`)
- Limit exposure: keep gateway behind firewall/load-balancer; disable browser-origin traffic.

## Troubleshooting
- HTTP 429/502/503 from providers: automatic retries up to 3 attempts with backoff; persistent failures surface in logs.
- “response body too large”: bump limits only where safe; otherwise reduce payload size.
- Proxy not applied: confirm proxy string parseable; check tests `ProviderFactoryTest` for expected behavior.
- Interrupt flags: ChannelManager preserves thread interrupt status—clear interrupts between threaded invocations if reusing threads.
