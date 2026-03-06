# Message Flow Architecture

## Overview

JClaw implements a **unified message bus architecture** where all inbound messages flow through the MessageBus to the AgentLoop, and all outbound messages are published back through the bus to their respective channels.

## Architecture Diagram

```
┌──────────────┐          ┌──────────────┐           ┌───────────┐         ┌──────────────┐
│ Telegram     │── pub ──▶│              │── sub ───▶│  Inbound  │────────▶│  AgentLoop   │
│ Discord      │          │  MessageBus  │           │   Loop    │         │              │
│ Gateway WS   │          │   (Broker)   │           │  (Main)   │         │  Tool Exec   │
│ Gateway HTTP │          │              │◀── pub ───│           │◀────────│  Iteration   │
└──────────────┘          └──────────────┘           └───────────┘         └──────────────┘
                               │                        │
                               │                        │ pub OutboundMessage
                               │                        ▼
                               │                  ┌───────────┐
                               │                  │  Outbound │
                               │                  │   Loop    │
                               │                  │  (Main)   │
                               │                  └───────────┘
                               │                        │
                         sub   │◀───────────────────────┘
                               │
                               ▼
                        ┌─────────────┐
                        │  Telegram   │
                        │  Discord    │
                        │  Gateway WS │
                        └─────────────┘
```

## Message Flow

### 1. Inbound Path (User → Agent)

```
User sends message
  ↓
Channel (Telegram/Discord/WebSocket/HTTP)
  ↓
Publishes InboundMessage to MessageBus
  ↓
Inbound Loop consumes InboundMessage (startInboundLoop in Main.java)
  ↓
Calls AgentLoop.processDirect()
  ↓
Agent runs iterative tool execution loop
  ↓
Returns final response
  ↓
Publishes OutboundMessage to MessageBus
```

### 2. Outbound Path (Agent → User)

```
OutboundMessage published to MessageBus
  ↓
Two parallel consumers:
  ├─▶ ChannelManager consumes for Telegram/Discord/etc
  └─▶ Outbound Loop consumes for WebSocket responses
  ↓
Message delivered to user
```

## Components

### MessageBus (`com.jclaw.bus.MessageBus`)

**Purpose**: Central pub/sub broker for all messages

**Methods**:
- `publishInbound(InboundMessage)` - Publish incoming user message
- `consumeInbound(timeout)` - Block and wait for inbound message
- `publishOutbound(OutboundMessage)` - Publish agent response
- `consumeOutbound(timeout)` - Block and wait for outbound message

**Message Types**:

```java
InboundMessage(
    String channel,      // "telegram", "discord", "websocket", "http"
    String chatId,       // Session/chat/user ID
    String content,      // User message text
    String sessionKey,   // Optional session key for AgentLoop
    Map<String, Object> metadata  // Attachments, etc
)

OutboundMessage(
    String channel,      // Target channel
    String chatId,       // Target session/chat/user
    String content,      // Response text
    Map<String, Object> metadata  // Formatting, attachments, etc
)
```

### Inbound Loop (`Main.startInboundLoop()`)

**Purpose**: Consume all inbound messages and route to AgentLoop

**Process**:
1. Wait for `InboundMessage` from bus (blocking with timeout)
2. Update `StateManager` with last channel/chat
3. Call `AgentLoop.processDirect(content, sessionKey)`
4. Publish response as `OutboundMessage`
5. Repeat

**Thread**: Daemon thread `jclaw-gateway-inbound`

### Outbound Loop (`Main.startOutboundLoop()`)

**Purpose**: Route outbound messages to Gateway WebSocket clients

**Process**:
1. Wait for `OutboundMessage` from bus (blocking with timeout)
2. If channel is "websocket", call `GatewayService.sendToSession()`
3. Other channels handled by `ChannelManager`
4. Repeat

**Thread**: Daemon thread `jclaw-gateway-outbound`

### AgentLoop (`com.jclaw.agent.AgentLoop`)

**Purpose**: Process user messages with LLM + iterative tool execution

**Key Method**: `processDirect(String message, String sessionKey)`

**Does NOT**:
- Interact with MessageBus directly
- Know about channels or routing
- Handle persistence (SessionManager does that)

**Does**:
- Maintain conversation history
- Run iterative LLM → tool execution loop
- Return final text response

### GatewayService (`com.jclaw.gateway.GatewayService`)

**Before (Wrong)**:
```java
// Direct call - bypasses message bus!
String response = agent.processDirect(message, session);
ctx.json(Map.of("response", response));
```

**After (Correct)**:
```java
// Publish to bus - common flow
messageBus.publishInbound(new InboundMessage(
    "websocket",
    sessionId,
    message,
    sessionKey,
    null
));

// HTTP: Return 202 Accepted (async)
// WebSocket: Response arrives via outbound loop
```

**WebSocket Flow**:
1. Client sends message via `/ws`
2. Gateway publishes `InboundMessage(channel="websocket")`
3. Inbound loop processes → AgentLoop → OutboundMessage
4. Outbound loop receives OutboundMessage
5. Calls `gateway.sendToSession(sessionId, response)`
6. WebSocket client receives JSON response

**HTTP Flow**:
1. Client POSTs to `/agent/message`
2. Gateway publishes `InboundMessage(channel="http")`
3. Returns `202 Accepted` immediately (fire-and-forget)
4. Agent processes in background
5. No HTTP response sent (use WebSocket for synchronous)

### ChannelManager (`com.jclaw.channels.ChannelManager`)

**Purpose**: Manage Telegram/Discord/etc channel lifecycle

**Inbound**: Each channel publishes `InboundMessage` to bus when receiving messages

**Outbound**: Consumes `OutboundMessage` from bus and routes to appropriate channel

**Channels**:
- `TelegramChannel` - Telegram Bot API
- `DiscordChannel` - Discord JDA
- (Future: Slack, WhatsApp, etc.)

## Runtime Orchestration

### Main.runGateway() Startup Sequence

```java
// 1. Initialize core services
AgentLoop agent = new AgentLoop(workspace, config, provider);
MessageBus bus = new MessageBus();
StateManager state = new StateManager(workspace);

// 2. Create gateway and channels
GatewayService gateway = new GatewayService(config, bus);  // ← Uses bus, not agent!
ChannelManager channels = new ChannelManager(config, bus);
channels.initializeChannels();

// 3. Create cron and heartbeat
CronService cron = createGatewayCronService(agent, bus, state, config);
HeartbeatService heartbeat = createGatewayHeartbeatService(agent, bus, state, config);

// 4. Start message processing loops
Thread inboundLoop = startInboundLoop(agent, bus, state, running);
Thread outboundLoop = startOutboundLoop(gateway, bus, running);

// 5. Start services
gateway.start();
channels.startAll();
heartbeat.start();
```

### Shutdown Sequence

```java
running.set(false);
inboundLoop.interrupt();   // Stop consuming inbound
outboundLoop.interrupt();  // Stop consuming outbound
heartbeat.stop();
cronService.shutdown();
channels.stopAll();
bus.close();               // Close message queues
gateway.stop();
```

## Key Design Decisions

### Why MessageBus Instead of Direct Calls?

**Benefits**:
1. **Unified flow**: All messages (channels + gateway) go through same path
2. **Decoupling**: Gateway doesn't need AgentLoop reference
3. **Testing**: Can inject mock bus, capture messages
4. **Monitoring**: Single place to log/track all messages
5. **Async**: HTTP can return immediately while processing happens
6. **Scalability**: Could move to distributed queue (Redis, Kafka) later

### HTTP vs WebSocket

**HTTP (`/agent/message`)**:
- Fire-and-forget (202 Accepted)
- Use for commands, async operations
- No response delivery

**WebSocket (`/ws`)**:
- Bidirectional, persistent connection
- Real-time responses
- Use for chat, interactive sessions

**Recommendation**: Use WebSocket for agent interactions

## Testing Message Flow

### Unit Tests

```java
@Test
void testMessageBusFlow() {
    MessageBus bus = new MessageBus();

    // Publish inbound
    bus.publishInbound(new InboundMessage(
        "test", "session1", "Hello", null, null
    ));

    // Consume
    InboundMessage msg = bus.consumeInbound(1, TimeUnit.SECONDS);
    assertEquals("Hello", msg.content());

    // Publish outbound
    bus.publishOutbound(new OutboundMessage(
        "test", "session1", "Response", null
    ));

    // Consume
    OutboundMessage out = bus.consumeOutbound(1, TimeUnit.SECONDS);
    assertEquals("Response", out.content());
}
```

### Integration Test

See `ServicesIntegrationTest.java` for full gateway → bus → agent → response flow testing.

## Debugging Tips

### Enable Message Flow Logging

Add to `logback.xml`:
```xml
<logger name="com.jclaw.bus.MessageBus" level="DEBUG"/>
<logger name="com.jclaw.gateway.GatewayService" level="DEBUG"/>
<logger name="com.jclaw.agent.AgentLoop" level="DEBUG"/>
```

### Check Message Queue Depth

MessageBus uses `LinkedBlockingQueue` - check size if messages are backing up:
```java
// In MessageBus.java, add:
public int inboundQueueSize() {
    return inboundMessages.size();
}
```

### Verify Loop Threads Running

```bash
jps  # Get PID
jstack <pid> | grep jclaw-gateway
```

Should see:
- `jclaw-gateway-inbound`
- `jclaw-gateway-outbound`

## Future Enhancements

1. **Distributed Message Bus**: Replace in-memory queues with Redis Pub/Sub or Kafka
2. **Message Persistence**: Save messages to database for replay/audit
3. **Priority Queues**: Urgent messages jump the queue
4. **Rate Limiting**: Per-user, per-channel limits
5. **Message Batching**: Process multiple messages in one LLM call
6. **Streaming Responses**: Publish partial responses as they're generated
