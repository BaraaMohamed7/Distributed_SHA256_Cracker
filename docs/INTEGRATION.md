# Integrating Networking with Coordinator, Worker, and Engine

## 1. Goal

Use the Networking module as a low-level transport without allowing socket code to spread through the rest of the project. The intended dependency direction is:

```text
             Application message protocol
                         │
             Coordinator / Worker / Engine
                         │
               MessageListener adapter
                         │
              TcpServer / TcpClient
                         │
              Connection + FrameCodec
                         │
                       TCP
```

Networking should know how to move a framed `byte[]`; the application modules should know what those bytes represent and what action to take.

**Important:** The actual Coordinator, Worker, and Engine APIs were not included in this module ZIP. Therefore, the examples below show an integration pattern, not claims about existing project classes or finalized method names. Adapt the example to the team's real interfaces.

## 2. Agree on the application message protocol first

The transport only delivers bytes. Before connecting modules, agree on a shared message format. For example, the team could use UTF-8 JSON with an envelope such as:

```json
{
  "protocolVersion": 1,
  "messageId": "unique-message-id",
  "type": "TASK_ASSIGN",
  "senderId": "coordinator-1",
  "payload": {
    "taskId": "task-42",
    "taskType": "example",
    "input": {}
  }
}
```

This is an illustrative proposal, not a format implemented by this module. The team must decide:

- Supported message types and their exact names.
- Required and optional fields for each type.
- How IDs are generated and correlated across requests/replies.
- How errors are represented.
- How protocol versions are negotiated or handled.
- Maximum application-level payload size (the transport hard limit is 16 MiB).
- Character encoding and serialization library.

Possible message categories (confirm against the system design): registration/handshake, heartbeat, task assignment, task accepted/rejected, task result, task failure, and graceful shutdown.

## 3. Inputs and outputs at the module boundary

| Direction | Input to Networking | Output from Networking | Next responsibility |
|---|---|---|---|
| Coordinator accepts Worker | Listening port and a `MessageListener` | New `Connection` events and payload callbacks | Coordinator identifies/registers the Worker and validates its messages. |
| Worker connects to Coordinator | Coordinator host, port, and listener | Connected transport; incoming payload callbacks | Worker decodes commands and passes tasks to its task executor. |
| Worker sends a result | Serialized result as `byte[]` | Payload queued for transmission | Coordinator decodes, correlates, validates, and records the result. |
| Either side disconnects | Socket EOF or I/O failure | `onDisconnect(connection, cause)` | Application updates availability and applies retry/recovery policy. |

The Networking API does not return a decoded task/result object. Its message input/output type is `byte[]`.

## 4. Suggested responsibilities by module

### Coordinator

- Own the server lifecycle (or receive it from the application's composition/root component).
- Start a `TcpServer` on the configured port.
- Use a `MessageListener` adapter to receive payloads.
- Decode and validate the agreed message envelope.
- Associate each `Connection` with the relevant Worker identity after the application-level registration/handshake succeeds.
- Route task assignments and control messages using the project's existing scheduling logic.
- Remove disconnected Workers from the active registry and decide what happens to their in-flight tasks.

### Worker

- Create a `TcpClient` using the Coordinator address and port from configuration.
- Start the client during Worker startup.
- Decode incoming payloads and pass valid task messages to the Worker task queue/executor.
- Do not execute a long task directly inside `onMessage()`; return quickly so the reader thread can receive more messages.
- Serialize task results/errors and call `TcpClient.send(bytes)`.
- Stop the client during Worker shutdown.

### Engine

- Keep computation/business logic independent of sockets.
- Receive a typed task from the Worker layer through the existing Engine API.
- Return a typed result/error to the Worker layer.
- Let the Worker/application protocol layer serialize the result before sending it through Networking.

The exact ownership may differ in the final architecture. The key rule is that Engine should not need to know about `Socket`, `InputStream`, or `FrameCodec` unless the team explicitly chooses a different boundary.

## 5. Adapter example

A listener can act as the boundary between raw transport payloads and the application's message handler. The `ApplicationMessageHandler` below is a placeholder interface; replace it with the real Coordinator or Worker service.

```java
package integration;

import networking.Connection;
import networking.MessageListener;

import java.io.IOException;

public final class ApplicationListener implements MessageListener {
    private final ApplicationMessageHandler handler;

    public ApplicationListener(ApplicationMessageHandler handler) {
        this.handler = handler;
    }

    @Override
    public void onMessage(Connection connection, byte[] payload) {
        // Decode/validate in the protocol layer, then dispatch to application logic.
        // For long-running work, the handler should enqueue it and return quickly.
        handler.handleIncoming(connection, payload);
    }

    @Override
    public void onDisconnect(Connection connection, IOException cause) {
        handler.handleDisconnect(connection, cause);
    }
}
```

Placeholder contract:

```java
public interface ApplicationMessageHandler {
    void handleIncoming(Connection connection, byte[] payload);
    void handleDisconnect(Connection connection, IOException cause);
}
```

If parsing can fail, the protocol layer should catch malformed-message errors and apply the agreed policy (for example, send a protocol error and close the connection). Do not let invalid application data corrupt Coordinator/Worker state.

## 6. Example wiring

### Coordinator-side server

```java
ApplicationListener listener = new ApplicationListener(coordinatorMessageHandler);
TcpServer server = new TcpServer(configuredPort, listener);
server.start();
```

### Worker-side client

```java
ApplicationListener listener = new ApplicationListener(workerMessageHandler);
TcpClient client = new TcpClient(coordinatorHost, coordinatorPort, listener);
client.start();

// Later, after serializing an application message:
client.send(serializedMessageBytes);
```

`configuredPort`, `coordinatorHost`, `coordinatorPort`, `coordinatorMessageHandler`, and `workerMessageHandler` are placeholders for the real project's configuration and services.

## 7. Startup and shutdown ordering

A possible application lifecycle is:

1. Load and validate network configuration (host, port, timeouts).
2. Construct the application message protocol/serializer and message handlers.
3. Construct the Networking listener adapter.
4. Start the Coordinator server before starting Workers that need to connect to it.
5. Start Worker clients and perform the application-level registration/handshake.
6. During shutdown, stop accepting new clients, notify/stop application work according to project policy, then stop the server/client transports.
7. Mark disconnected Workers unavailable and apply the agreed in-flight task recovery policy.

The exact order for draining tasks versus closing sockets must be agreed with the system's shutdown requirements.

## 8. Threading and concurrency integration rules

- `onMessage()` runs on a connection reader thread. Dispatch task execution to the Worker's executor/queue rather than running it inline.
- Different clients can invoke the shared server listener concurrently. Protect shared Coordinator registries and scheduler state.
- `send()` only queues the payload. Do not mark a task as remotely completed just because `send()` returned.
- Define application-level acknowledgements if the Coordinator needs to know that a Worker accepted or completed a task.
- Make disconnect handling idempotent because shutdown and I/O failure can occur close together.

## 9. Shared contracts and team decisions

Before merging the modules, confirm these items with the team:

1. **Lifecycle:** Should `NetworkComponent` align with the shared component interface proposed in the project's shared-contracts work? Do not assume the local interface is final.
2. **Listener contract:** Is `MessageListener` the agreed callback interface, or should it adapt to a project-wide event/message handler contract?
3. **Message protocol:** What serializer and envelope will all modules use?
4. **Identity:** How does a newly connected Worker prove its identity and become associated with a `Connection`?
5. **Task semantics:** What acknowledgements, retries, duplicate detection, and result correlation are required?
6. **Liveness:** Who sends heartbeats, how often, and after what timeout is a Worker considered unavailable?
7. **Security:** What authentication and TLS requirements apply in the deployment environment?
8. **Backpressure:** What should happen when a sender queues messages faster than the socket can transmit them?
9. **Connection cleanup:** Should the server remove closed connections immediately and expose a separate active-connection registry?
10. **Failure recovery:** What happens to tasks assigned to a Worker that disconnects before returning a result?

## 10. Integration acceptance checklist

- [ ] Coordinator starts a server and reports the actual bound port.
- [ ] Worker connects using configured host/port and a bounded timeout.
- [ ] Both sides use the same length-prefixed frame format.
- [ ] Both sides encode/decode the same agreed application protocol.
- [ ] A Worker registration/handshake associates a connection with a Worker ID.
- [ ] Coordinator can send a task and Worker can dispatch it without blocking the reader thread.
- [ ] Worker can return a result and Coordinator correlates it with the correct task.
- [ ] A disconnected Worker is marked unavailable and removed from active routing.
- [ ] In-flight task behavior on disconnect is defined and tested.
- [ ] Startup/shutdown and repeated stop behavior are tested.
- [ ] Security, queue limits, and liveness requirements are addressed for the target deployment.

## 11. What this module does not provide

Do not assume the Networking module currently provides JSON serialization, message schemas, Worker registration, authentication, TLS, heartbeat, task assignment, result persistence, retry, reconnect, or scheduling. Those must be implemented and agreed in the appropriate project modules.
