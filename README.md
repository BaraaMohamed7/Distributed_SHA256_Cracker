# Distributed SHA-256 Cracker

## Build and run

Install JDK 17 or later and run the build from the project root on each device.

Linux or macOS:

```bash
find src -name '*.java' -print0 | xargs -0 javac --release 17 -d out
```

Windows PowerShell:

```powershell
$sources = Get-ChildItem src -Recurse -Filter *.java | ForEach-Object { $_.FullName }
javac --release 17 -d out $sources
```

### Try the demo on one device

Start the coordinator first. When it prints its listening port, start the worker in a second terminal.

```text
java -cp out CoordinatorMain 5000 1
java -cp out WorkerMain 127.0.0.1 5000
```

### Try on separate devices

On the worker device, replace `127.0.0.1` with the coordinator device's actual LAN IP. Find it on the coordinator with `ip -br -4 address` on Linux, `ipconfig` on Windows, or Network settings on macOS. Start both devices on the same network and allow inbound TCP on the coordinator's selected port. For a route error, check the coordinator IP and network. For a refused connection, check that `CoordinatorMain` is listening on the same port and that the firewall permits it.

The worker prints its thread count at startup. Append `1` to the worker command for a single-thread run. See [the integration guide](docs/INTEGRATION.md#run-a-configured-search) for the assignment's test vectors and the full coordinator command.

### Share one build with the team

After compiling, build a JAR with `jar --create --file sha256-cluster.jar -C out .`. Copy it to the other devices. With Java 17 or later, both roles use the same commands above with `-cp sha256-cluster.jar` in place of `-cp out`.

## Networking module

A lightweight Java TCP transport layer for the project. It provides server-side and client-side TCP communication, message framing, asynchronous sending/receiving, independent client connections, and connection lifecycle notifications.

> **Scope:** This module transports byte arrays. It does not implement application protocols, task scheduling, message serialization, authentication, encryption, or business logic. Those responsibilities belong to the modules that use the transport (for example, Coordinator, Worker, or Engine).

## 1. What this module provides

| Requirement | Implementation | Responsibility |
|---|---|---|
| NET-01 — TCP server | `TcpServer` | Listen on a port and accept multiple clients. |
| NET-02 — TCP client | `TcpClient` | Connect to a server with a bounded connection timeout and report connection failures as `IOException`. |
| NET-03 — Message framing | `FrameCodec` | Preserve message boundaries over TCP using a length-prefixed frame. |
| NET-04 — Multiple clients | One `Connection` per accepted socket | Keep each client's socket, reader, writer, and outgoing queue independent. |
| NET-05 — Asynchronous communication | `Connection` reader/writer threads and send queue | Queue outgoing messages and receive messages independently of writing. |
| NET-06 — Lifecycle and disconnect handling | `Connection`, `TcpServer`, `TcpClient`, `MessageListener` | Close sockets/threads and notify application code when a connection ends. |

See [`docs/NETWORKING.md`](docs/NETWORKING.md) for the full API reference and [`docs/INTEGRATION.md`](docs/INTEGRATION.md) for integration guidance for the other project modules.

## 2. Requirements

- JDK 17 or later for the full project.
- No third-party libraries are required by this module or its current tests.
- A network interface or loopback access for running the TCP tests.

Check the installed Java version:

```bash
java -version
javac -version
```

## 3. Project structure

```text
.
├── README.md
├── docs/
│   ├── NETWORKING.md
│   └── INTEGRATION.md
└── src/
    └── networking/
        ├── Connection.java
        ├── FrameCodec.java
        ├── MessageListener.java
        ├── NetworkComponent.java
        ├── TcpClient.java
        ├── TcpServer.java
        └── tests/
            ├── AsyncCommunicationTest.java
            ├── CapturingListener.java
            ├── ConnectionLifecycleTest.java
            ├── DisconnectCapturingListener.java
            ├── EchoListener.java
            ├── FrameCodecTest.java
            ├── MultipleClientsTest.java
            ├── RecordingListener.java
            ├── SlowTaskListener.java
            ├── TcpClientTest.java
            ├── TcpServerLoopbackTest.java
            └── TestRunner.java
```

## 4. Compile and run

Run these commands from the module root (the directory containing `src/`):

```bash
mkdir -p out
javac -d out src/networking/*.java src/networking/tests/*.java
java -cp out networking.tests.TestRunner
```

The test runner prints `[PASS]` or `[FAIL]` for each assertion and exits with a non-zero status if a test fails. It uses a small in-repository test harness; JUnit or another test dependency is not currently required.

To remove compiled files:

```bash
rm -rf out
```

## 5. Quick start: server

```java
import networking.Connection;
import networking.MessageListener;
import networking.TcpServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

public class ExampleServer {
    public static void main(String[] args) throws Exception {
        MessageListener listener = new MessageListener() {
            @Override
            public void onMessage(Connection connection, byte[] payload) {
                String message = new String(payload, StandardCharsets.UTF_8);
                System.out.println("Received: " + message);
                connection.send(("ACK: " + message).getBytes(StandardCharsets.UTF_8));
            }

            @Override
            public void onDisconnect(Connection connection, IOException cause) {
                System.out.println("Disconnected: " + connection.remoteAddress());
                if (cause != null) {
                    cause.printStackTrace();
                }
            }
        };

        TcpServer server = new TcpServer(5000, listener);
        server.start();

        // Keep the application alive while the server is needed.
        // Call server.stop() during application shutdown.
    }
}
```

## 6. Quick start: client

```java
import networking.Connection;
import networking.MessageListener;
import networking.TcpClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

public class ExampleClient {
    public static void main(String[] args) throws Exception {
        MessageListener listener = new MessageListener() {
            @Override
            public void onMessage(Connection connection, byte[] payload) {
                System.out.println("Server replied: " +
                    new String(payload, StandardCharsets.UTF_8));
            }

            @Override
            public void onDisconnect(Connection connection, IOException cause) {
                System.out.println("Server connection ended");
            }
        };

        TcpClient client = new TcpClient("127.0.0.1", 5000, listener);
        client.start();
        client.send("Hello server".getBytes(StandardCharsets.UTF_8));

        // Call client.stop() when the client no longer needs the connection.
    }
}
```

`send()` queues bytes; it does not return a response. Replies arrive later through `MessageListener.onMessage()`.

## 7. Wire format

TCP is a byte stream and does not preserve application message boundaries. This module adds a frame around every payload:

```text
+------------------------------+-----------------------------+
| 4-byte signed length (big-endian) | payload (exactly N bytes) |
+------------------------------+-----------------------------+
```

- The length is the number of payload bytes, not the number of characters.
- The maximum accepted payload is 16 MiB (`FrameCodec.MAX_FRAME_SIZE`).
- A receiver reads the complete 4-byte header and then exactly the declared payload length.
- Application code should agree on a payload encoding/protocol (for example UTF-8 JSON) with the other modules. The transport itself treats payloads as opaque bytes.

## 8. Important integration and safety notes

- Both peers must use this framing format. A peer that sends plain, unframed TCP data is not compatible with `Connection`'s reader.
- `onMessage()` is called on that connection's reader thread. Do not run long CPU tasks, blocking database calls, or long waits directly inside it. Dispatch work to the Coordinator/Worker's executor or task queue and return quickly.
- `send()` is asynchronous and has no delivery acknowledgement. A successful return means the payload was queued locally, not that the remote application received or processed it.
- The outgoing queue is currently unbounded. The application should avoid unlimited message production or add a bounded/backpressure policy before high-volume production use.
- This module currently has no TLS, peer authentication, authorization, heartbeat, automatic reconnect, or application-level retry. Add these at the appropriate layer before exposing it to untrusted networks.
- `NetworkComponent` is a module-local proposed lifecycle contract. Coordinate with the team before treating it as the shared project-wide interface.

## 9. Current status and integration boundary

The module is self-contained and its tests use test listeners instead of depending on Coordinator, Worker, or Engine. The integration document explains a safe adapter-based approach without assuming that the other modules' final interfaces have already been agreed.
