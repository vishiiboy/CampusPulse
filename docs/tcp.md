# CampusPulse TCP Staff Command Service

**Network Programming – Assignment 02 | Member 1: TCP Socket Programming**
**Package:** `lk.ac.uom.campuspulse.tcp` · **Default port:** `6000`

---

## 1. Purpose

Staff use a TCP client to **report incidents**, **acknowledge alerts**, and **change monitoring thresholds**. Every request gets exactly one reply (`OK|...` or `ERROR|CODE|...`).

TCP fits this because these messages must not be lost or reordered. A dropped `INCIDENT` or `ACK` is unacceptable. UDP is used for sensor telemetry, where an occasional lost packet doesn't matter.

| TCP property | What it gives CampusPulse |
|---|---|
| Connection-oriented (3-way handshake) | The client knows the server is reachable before sending a report |
| Reliable, ordered byte stream | The reply read after a command is that command's reply |
| Retransmission & flow control by the OS | No application-level resend logic is needed |

```
 StaffClient (Socket)                         TcpCommandServer (ServerSocket :6000)
        |  ---- SYN / SYN-ACK / ACK ---->        tcp-acceptor thread: accept()
        |  <--- OK|CAMPUSPULSE-TCP|1.0 ---               |
        |                                                v  submitTask(handler)
        |  ---- INCIDENT|B201|SMOKE ---->        cp-worker-N (Member 4 pool)
        |                                          CommandProcessor -> IncidentRegistry
        |                                          TcpEventListener -> (multicast hook)
        |  <--- OK|INCIDENT-001 ---------
        |  ---- QUIT ------------------->
        |  <--- OK|BYE ------------------        socket closed
```

## 2. Protocol (line based, UTF-8, `|`-separated)

| Request | Success reply | Notes |
|---|---|---|
| *(on connect)* | `OK\|CAMPUSPULSE-TCP\|1.0\|Type HELP for commands` | Server greeting |
| `HELLO\|staff-01` | `OK\|WELCOME\|staff-01` | Optional; names the staff member for ACKs |
| `INCIDENT\|B201\|SMOKE[\|description]` | `OK\|INCIDENT-001` | Room = letter + 3 digits. Types: FIRE, SMOKE, MEDICAL (CRITICAL); SECURITY, POWER, HEAT, OCCUPANCY (WARNING); OTHER (INFO) |
| `ACK\|INCIDENT-001` or `ACK\|ALT-1001` | `OK\|ACKED\|INCIDENT-001\|staff-01` | Only the first ACK succeeds |
| `RESOLVE\|INCIDENT-001` | `OK\|RESOLVED\|INCIDENT-001` | |
| `STATUS\|INCIDENT-001` | `OK\|id\|room\|type\|severity\|status\|ackedBy\|message` | |
| `LIST` | `OK\|LIST\|n` + *n* lines | The only multi-line reply |
| `SET_THRESHOLD\|TEMP\|33.5` | `OK\|THRESHOLD\|TEMP\|33.5` | TEMP 0–80 °C, OCCUPANCY 1–100 % |
| `GET_THRESHOLD\|OCCUPANCY` | `OK\|THRESHOLD\|OCCUPANCY\|90.0` | Defaults: TEMP 35, OCCUPANCY 90 |
| `PING` / `HELP` / `QUIT` | `OK\|PONG\|time` / `OK\|HELP\|...` / `OK\|BYE` | |

**Error codes:** `BAD_ARGS`, `UNKNOWN_COMMAND`, `INVALID_ROOM`, `INVALID_TYPE`, `INVALID_VALUE`, `NOT_FOUND`, `ALREADY_ACKED`, `ALREADY_RESOLVED`, `TOO_LONG`, `TIMEOUT`, `BUSY`, `INTERNAL`. A bad command never closes the connection.

## 3. Classes

| Class | Role |
|---|---|
| `TcpCommandServer` | Binds `ServerSocket` (with `SO_REUSEADDR`), runs the accept loop on its own thread, hands each `Socket` to the `ConcurrencyManager`, tracks clients, stops cleanly |
| `TcpClientHandler` | One per connection: `readLine()` → process → write reply + `flush()`. Sets `SO_TIMEOUT` (idle timeout) and `TCP_NODELAY` |
| `CommandProcessor` | Parses and validates commands, builds replies; contains no socket code |
| `IncidentRegistry` / `Incident` | Thread-safe store (`ConcurrentHashMap`, `AtomicLong` IDs, synchronized state changes) |
| `TcpEventListener` | Hook for other modules (multicast, rules, HTTP) |
| `StaffClient` | Interactive / one-shot TCP client using `Socket` |
| `TcpServerMain` | Starts the service alone for the live demo |
| `TcpDemo` | Self-checking scenario run (28 checks) |
| `TcpProtocol` | Shared constants and message helpers |

## 4. Edge cases handled

- **Malformed input** → structured `ERROR`, connection stays open.
- **Lines over 512 characters** → `ERROR|TOO_LONG`.
- **Idle client** → after `SO_TIMEOUT` (5 min default) the server sends `ERROR|TIMEOUT` and frees the pool thread.
- **Client killed mid-session** → `SocketException` is logged and the session is cleaned up.
- **Thread pool saturated** → the connection receives `ERROR|BUSY` and is closed instead of hanging.
- **Two staff ACK the same incident at once** → only one succeeds (synchronized transition).
- **Restart right after stop** → `setReuseAddress(true)` avoids "Address already in use".
- **Faulty listener in another module** → caught; the TCP reply is still sent.

## 5. Integration

```java
ConcurrencyManager pool = new ConcurrencyManager(8);                 // Member 4
IncidentRegistry registry = new IncidentRegistry();
CommandProcessor processor = new CommandProcessor(registry);

processor.addListener(new TcpEventListener() {
    @Override public void onIncidentReported(Incident i) {
        multicastPublisher.publish(i);                               // Member 3
    }
    @Override public void onThresholdChanged(String metric, double v) {
        warningRules.setThreshold(metric, v);                        // Member 2 / core
    }
});

TcpCommandServer tcp = new TcpCommandServer(6000, pool, processor);
tcp.start();

// Member 2's rule engine can raise an alert staff can ACK over TCP:
registry.raiseAlert("B201", Incident.Type.HEAT, Incident.Severity.CRITICAL,
                    "UDP Sensor Rule", "High temperature 36.8C");

// Member 5: /api/alerts  -> registry.list()  (fields match js/api.js normalizeAlert)
//           /api/health  -> tcp.getStatus()  (status, port, activeClients, lastActivity...)
```

When the shared `core` state service is created, `IncidentRegistry` can delegate to it without changing the protocol code.

## 6. How to run

```powershell
# compile (from the CampusPulse folder)
javac --release 17 -d target/classes (Get-ChildItem -Recurse src/main/java -Filter *.java).FullName
# or with Maven:  mvn clean compile

# self-checking demo (exit code 0 = all checks passed)
java -cp target/classes lk.ac.uom.campuspulse.tcp.TcpDemo

# live demo: terminal 1
java -cp target/classes lk.ac.uom.campuspulse.tcp.TcpServerMain 6000
# terminals 2 and 3 (two staff clients at once)
java -cp target/classes lk.ac.uom.campuspulse.tcp.StaffClient localhost 6000
```

## 7. Two-minute presentation script

1. **(20 s)** Start `TcpServerMain`, point at the `START` log line: `ServerSocket` bound to port 6000.
2. **(30 s)** Client 1: `HELLO|staff-01`, then `INCIDENT|B201|SMOKE|Smoke near fume hood` → `OK|INCIDENT-001`. Show the server log: the `CONNECT` line names the pool worker thread, and `<-`/`->` lines show request and reply.
3. **(20 s)** Send `INCIDENT|B201` and `INCIDENT|xyz|FIRE` → structured errors, connection still open.
4. **(30 s)** Client 2: `HELLO|staff-02`, `ACK|INCIDENT-001` → `OK|ACKED`. Client 1 tries `ACK|INCIDENT-001` → `ERROR|ALREADY_ACKED`. This shows reliable, consistent shared state.
5. **(20 s)** `SET_THRESHOLD|TEMP|33.5`, `LIST`, `QUIT` → `OK|BYE`. Explain: *TCP for commands that must arrive; UDP for telemetry that can tolerate loss.*
