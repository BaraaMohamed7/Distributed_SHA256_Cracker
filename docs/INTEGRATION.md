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

Section 2 defines the application protocol for the course project. The later Java examples illustrate how to connect application handlers to the existing transport.

## 2. Application protocol v1

The coordinator process runs one job. A worker registers on its own TCP connection and handles one assignment at a time. Both sides use a shared application codec inside the existing length-prefixed TCP frames.

Each application payload starts with a one-byte version (`1`) and a one-byte message type. The table lists the remaining fields in wire order. Integers are signed, big-endian Java `int` or `long` values. Each string is an `int` byte count followed by that many UTF-8 bytes. The target digest is exactly 32 bytes.

| Type | Direction | Payload fields |
|---|---|---|
| `1 REGISTER` | Worker → Coordinator | Positive `int threads` |
| `2 REGISTERED` | Coordinator → Worker | `long workerId` |
| `3 HEARTBEAT` | Worker → Coordinator | No fields. The coordinator identifies the worker by its connection. |
| `4 ASSIGN` | Coordinator → Worker | `long attemptId`, `long startInclusive`, `long endExclusive`, target digest, alphabet string, `int length` |
| `5 RESULT` | Worker → Coordinator | `long chunkId`, `long attemptId`, one-byte outcome, `long hashesComputed`, `long elapsedNanos`. For `FOUND`, append `long matchIndex` and a match string. |
| `6 ABORT` | Coordinator → Worker | No fields. A verified match ended the job. |
| `7 SHUTDOWN` | Coordinator → Worker | No fields. The coordinator is closing the job cleanly. |

`RESULT` outcomes are `1 FOUND`, `2 NOT_FOUND`, `3 CANCELED`, and `4 FAILED`. `NOT_FOUND` means the entire assigned range was checked. `CANCELED` and `FAILED` leave the range unfinished. For a failure with no measurements available, send zero for both counters and log the error locally.

- Send `REGISTER` first. The coordinator assigns a positive worker ID for logging and binds it to the connection. Send assignments only after `REGISTERED`. A rejected registration closes the connection.
- The `chunkId` is the assignment's `startInclusive`. The coordinator gives each assignment attempt a new positive `attemptId`. Accept a result only when its connection, chunk ID, and attempt ID match the current assignment. Ignore late or duplicate results.
- Workers send `HEARTBEAT` every second. The coordinator retires a worker after four seconds without a heartbeat, or immediately when TCP reports a disconnect. Each assignment also has a 30-second lease measured from dispatch on the coordinator's monotonic clock. Heartbeats keep the connection active. They leave the assignment deadline fixed. On either timeout, the coordinator closes the connection and requeues the exact range with a new attempt ID. On terminal `ABORT` or `SHUTDOWN`, workers close their task loops and connections.
- Close the connection on an unsupported version, unknown message type, malformed payload, or a message in the wrong direction. Validate string lengths against the bytes remaining in the frame before reading them and reject trailing bytes.

For example, an assignment of `[20, 30)` with attempt `7` has chunk ID `20`. If the worker disconnects, the coordinator can reassign `[20, 30)` with attempt `8`. A result carrying `(20, 7)` has expired. The result for `(20, 8)` can complete the chunk when it comes from the worker holding that assignment.

## 3. Inputs and outputs at the module boundary

| Direction | Input to Networking | Output from Networking | Next responsibility |
|---|---|---|---|
| Coordinator accepts Worker | Listening port and a `MessageListener` | Incoming payload and its `Connection` | Coordinator identifies/registers the Worker and validates its messages. |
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
- Route task assignments and control messages through the coordinator scheduler.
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

### Run one assignment locally

The Java 17 demo starts a coordinator and one worker in the same process and exchanges messages over loopback TCP.

```bash
find src -name '*.java' -print0 | xargs -0 javac --release 17 -d out
java -cp out Main
```

The worker registers, receives `[2, 4)` with attempt `7`, and reports `FOUND` for `bb` at index `3`.

### Run the same assignment on two devices

Use the same source and Java 17 or later on both devices. Compile on each machine from the project root.

```bash
find src -name '*.java' -print0 | xargs -0 javac --release 17 -d out
```

Start the coordinator first, then start one worker on the same network within two minutes.

```bash
java -cp out CoordinatorMain 5000 1
```

```bash
java -cp out WorkerMain COORDINATOR_LAN_IP 5000
```

Replace `COORDINATOR_LAN_IP` with the address shown on the coordinator device. Use `127.0.0.1` when both programs run on the same device. The worker connects to TCP port `5000`. The coordinator sends `SHUTDOWN` after receiving the result and prints `status=FOUND` and `match=bb index=3`. The worker waits for `SHUTDOWN` before closing its connection.

The worker defaults to one thread per detected physical core, capped by the JVM's available processor count. Linux counts unique physical cores among the logical CPUs allowed for the process. macOS reads `hw.physicalcpu`, and Windows sums `Win32_Processor.NumberOfCores` across sockets. If detection fails, the startup output identifies the JVM fallback. [Linux kernel documentation](https://www.kernel.org/doc/html/v5.7/admin-guide/cputopology.html) · [Apple documentation](https://developer.apple.com/documentation/kernel/1387446-sysctlbyname/determining_system_capabilities) · [Microsoft documentation](https://learn.microsoft.com/en-us/windows/win32/cimwin32prov/win32-processor)

To compare a single thread with the default count, run the same job again with `java -cp out WorkerMain COORDINATOR_LAN_IP 5000 1`. The standalone local benchmark uses the same default core detection and writes CSV results to the path provided as its first argument.

### Split the example between two workers

Run the coordinator on one device and a worker on each of two other devices. Start the coordinator with `java -cp out CoordinatorMain 5000 2` and run the same `WorkerMain` command above on both worker devices. The first worker to register gets `[0, 2)` (`aa`, `ab`), and the second gets `[2, 4)` (`ba`, `bb`). After a verified match, the coordinator stops assigning work and sends `ABORT` to workers with active assignments. The worker's TCP reader sets the cancellation flag that the search threads check. The coordinator waits at most one second from sending `ABORT` for workers to disconnect.

The four-candidate example can finish before a worker needs cancellation. Run `java -cp out AbortWorkersTest` to exercise `ABORT` while a worker is searching and see the measured time until disconnection.

### Run a configured search

Pass the port, SHA-256 hex digest, alphabet, candidate length, and chunk size in that order. Here is the assignment's lower-bound test.

```bash
java -cp out CoordinatorMain 5000 \
  ed968e840d10d2d313a870bc131a4e2c311d7ad09bdf32b3418147221f51a6e2 \
  abcdefghijklmnopqrstuvwxyz0123456789 5 1000000
```

Start `WorkerMain` with the coordinator address and port as usual. The coordinator makes chunks as workers become available. In this example, the first range is `[0, 1000000)`, and the expected result is `match=aaaaa index=0`. The original `CoordinatorMain 5000 1` and `CoordinatorMain 5000 2` commands still run the `bb` demo.

### Watch a worker lose its assignment

Run `java -cp out WorkerRecoveryTest` after compiling. Worker 1 takes `[0, 2)` with attempt `7`, and Worker 2 finishes `[2, 4)` with attempt `8`. When Worker 1 disconnects, goes silent, or keeps sending heartbeats past the chunk deadline, Worker 2 receives `[0, 2)` with attempt `9` and finishes the job. The lease test uses a shorter deadline to demonstrate the same behavior over loopback TCP.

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

## 9. Integration decisions

The protocol, identity, and retry rules are defined in section 2. The remaining implementation decisions concern the module boundaries:

1. **Lifecycle:** Should `NetworkComponent` align with the shared component interface proposed in the project's shared-contracts work? Do not assume the local interface is final.
2. **Listener contract:** Is `MessageListener` the agreed callback interface, or should it adapt to a project-wide event/message handler contract?
3. **Security:** What authentication and TLS requirements apply in the deployment environment?
4. **Backpressure:** What should happen when a sender queues messages faster than the socket can transmit them?
5. **Connection cleanup:** Should the server remove closed connections immediately and expose a separate active-connection registry?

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
