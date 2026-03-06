# Channels & Gateway Runbook

## Telegram
- Class: `com.jclaw.channels.TelegramChannel`
- Config:
  - `config.telegram.token` (bot token)
  - `config.telegram.proxy` (optional, http/https/socks* URI string)
  - Allowed senders: inherits from `AbstractChannel` allowlist (see config)
- HTTP client: shared OkHttp pool with 30s connect, 60s read, 120s call, 2 MB cap; proxy applied via `configureProxy`.
- Behavior:
  - Long-polling via TelegramBots client (OkHttp-backed).
  - Media handled through `MediaDownloader` (size-limited).
- Testing hooks: `getHttpClientForTests()` exposes client for assertions.

## WhatsApp (mautrix bridge)
- Class: `com.jclaw.channels.WhatsAppChannel`
- Config: `config.whatsapp.bridgeUrl`, allowlist (`allowFrom`)
- HTTP: OkHttp with readTimeout=0 (WebSocket), 30s connect, response cap applied.
- Reconnect: exponential backoff, max 30s; WebSocket events update state.
- Media: uses `MediaDownloader` for attachments.

## Media Downloader
- Class: `com.jclaw.channels.MediaDownloader`
- Limits: capped to `MediaContract.MAX_MEDIA_FILE_BYTES` (~same as tool/media limits); rejects oversize by Content-Length and streaming count.
- Timeouts: 30s connect, 60s read; shared pool.
- Headers: optional per-download headers; GET only.

## Gateway (HTTP/WS)
- Classes: `com.jclaw.gateway.GatewayService`, integration tests present.
- Security highlights (see SECURITY_FEATURES.md):
  - API key header (`X-API-Key` / Bearer) required on public binds.
  - CORS/Origin blocked; WebSocket origin enforcement.
  - Body/message size caps ~2 MB.
- Suggestions:
  - Keep gateway behind TLS+auth; avoid browser clients.
  - Rate limiting defaults 60 req/60s public; tune per deployment.

## Inbound Queue Policy
- Class: `com.jclaw.channels.InboundQueuePolicy`
- Provides `formatBusyMessage` and `shouldRejectOrPublish` for backpressure; used by ChannelManager.

## Channel Manager
- Class: `com.jclaw.channels.ChannelManager`
- Restores interrupt flags on outbound send failures (tested in `ChannelManagerIntegrationTest`).
- Uses MDC `requestId` propagation.

## Config Cheatsheet (typical)
- `config.telegram.token`
- `config.telegram.proxy`
- `config.whatsapp.bridgeUrl`
- `config.gateway.apiKey` (and TLS options)
- Allowlist per channel via config’s `allowFrom`

## Operational Tips
- Monitor WebSocket connect/reconnect logs (WhatsApp).
- For Telegram proxy: supports http/https/socks4/socks5 scheme; invalid proxy throws.
- Media failures: look for logs mentioning “response body too large” or Content-Length rejection.
