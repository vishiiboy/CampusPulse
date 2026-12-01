# CampusPulse Concurrency Foundation

**Network Programming – Assignment 02 | Member 4: Multithreaded Server Applications**  
**Package:** `lk.ac.uom.campuspulse.concurrency`

---

## 1. Overview & Architecture

In CampusPulse, concurrent server workloads arrive from multiple network modules:
- **TCP staff command sessions (Member 1 — integrated):** `TcpCommandServer` accepts connections and dispatches each `TcpClientHandler` onto `ConcurrencyManager`.
- **UDP sensor datagrams (Member 2 — integrated):** `UdpReceiver` runs a dedicated `DatagramSocket` receive loop, captures an immutable payload/sender copy per datagram, and dispatches validation, rule checks, and callbacks onto a dedicated UDP `ConcurrencyManager`.
- **HTTP status & API endpoints (Member 5 — pending integration):** The HTTP health endpoint (`GET /api/health`) can read live `ConcurrencyMetrics` from `ConcurrencyManager`.

Creating an unbounded thread per connection or datagram (`new Thread(...)`) risks resource exhaustion under concurrent client bursts. The **Concurrency Foundation** uses a fixed-size `ThreadPoolExecutor` backed by a bounded `LinkedBlockingQueue` so concurrency remains predictable and observable.

```
                    CampusPulse Concurrency Foundation
                   +----------------------------------+
                   |       ConcurrencyManager         |
                   |                                  |
Incoming Tasks --->|  [Bounded LinkedBlockingQueue]   |
(Runnable/Callable)|                 |                |
                   |                 v                |
                   |      [Fixed ThreadPoolExecutor]  |
                   |   +--------------------------+   |
                   |   | cp-worker-1 | cp-worker-2|   |
                   |   | cp-worker-3 | cp-worker-4|   |
                   |   +--------------------------+   |
                   |                 |                |
                   |                 v                |
                   |   Atomic Metric Accumulators     |
                   |   (Submitted, Active, Completed, |
                   |    Failed, Rejected, Cancelled)  |
                   +----------------------------------+
```

---

## 2. Key Components & Metric Semantics

### 2.1 `ConcurrencyManager`
The central thread pool manager in `lk.ac.uom.campuspulse.concurrency`:
- **Fixed Worker Pool:** `ThreadPoolExecutor` with `corePoolSize == maximumPoolSize == poolSize` (defaults to `max(4, availableProcessors * 2)`).
- **Named Worker Threads:** Custom `ThreadFactory` creating non-daemon threads named `cp-worker-1`, `cp-worker-2`, etc.
- **Bounded Queue & Rejection Policy:** `LinkedBlockingQueue<>(queueCapacity)` (default `1000`) with `CustomRejectionHandler`, throwing `RejectedExecutionException` with diagnostic context when full or shut down.
- **Exception Containment:**
  - `submitTask(Runnable)` catches `Throwable`s, logs them, increments `failedTasks`, and keeps worker threads alive for subsequent tasks (only JVM `Error`s propagate).
  - `submitTask(Callable<T>)` increments `failedTasks` on exception and propagates the failure through `Future.get()` as `ExecutionException`.
- **Two-Phase Graceful & Forced Shutdown (`shutdown(timeout, unit)`):**
  1. Calls `executor.shutdown()` and awaits termination up to `timeout`.
  2. If tasks do not finish in time (or if interrupted), calls `executor.shutdownNow()` and cancels every drained queued `Future<?>` (`future.cancel(false)`) so callers waiting on queued `Callable` `Future`s receive `CancellationException` instead of hanging indefinitely.
  3. Repeated `shutdown(...)` calls are safe and idempotent.

### 2.2 `ConcurrencyMetrics` & Exact Metric Definitions
`ConcurrencyMetrics` is an immutable snapshot record returned by `concurrencyManager.getMetrics()`:

| Metric | Accessor / Getter | Exact Definition |
|---|---|---|
| `submittedTasks` | `submittedTasks()` / `getSubmittedTaskCount()` | Total tasks **accepted** into the executor pool or bounded queue. Rejected submissions are **not** counted as submitted. |
| `completedTasks` | `completedTasks()` / `getCompletedTaskCount()` | Accepted tasks that finished normally without throwing an uncaught exception or being cancelled. |
| `failedTasks` | `failedTasks()` / `getFailedTaskCount()` | Accepted tasks that threw an exception during execution (`task.run()` / `task.call()`). |
| `rejectedTasks` | `rejectedTasks()` / `getRejectedTaskCount()` | Task submissions refused with `RejectedExecutionException` (either because the bounded queue was full or because `shutdown` had already commenced). |
| `cancelledTasks` | `cancelledTasks()` / `getCancelledTaskCount()` | Accepted tasks still sitting in the bounded queue that were drained and cancelled during forced shutdown (`shutdownNow`). |
| `activeTasks` | `activeTasks()` / `getActiveTaskCount()` | Accepted tasks currently executing inside `cp-worker-*` threads. |
| `queuedTasks` | `queuedTasks()` / `getQueueSize()` | Accepted tasks currently waiting in the bounded `LinkedBlockingQueue`. |
| `poolSize` | `poolSize()` / `getPoolSize()` | Configured fixed number of worker threads in the pool. |
| `isShutdown` | `isShutdown()` | `true` once shutdown has been initiated. |
| `isTerminated` | `isTerminated()` | `true` once shutdown was initiated and all tasks and worker threads have stopped. |

> **Backward Compatibility:** `ConcurrencyMetrics` retains its original 8-field constructor as an overload defaulting `rejectedTasks` and `cancelledTasks` to `0L`, preserving compatibility with any caller constructed against the original signature.

---

## 3. Public API Reference

```java
// Initialization
ConcurrencyManager manager = new ConcurrencyManager();               // Default pool size & queue (1000)
ConcurrencyManager manager = new ConcurrencyManager(int poolSize);   // Custom pool size, default queue
ConcurrencyManager manager = new ConcurrencyManager(int poolSize, int queueCapacity);

// Task Submission
void submitTask(Runnable task);              // Asynchronous fire-and-forget
<T> Future<T> submitTask(Callable<T> task);  // Asynchronous with Future<T> result

// Observability
ConcurrencyMetrics getMetrics();             // Immutable metrics snapshot
long getSubmittedTaskCount();
long getCompletedTaskCount();
long getFailedTaskCount();
long getRejectedTaskCount();
long getCancelledTaskCount();
long getActiveTaskCount();
int getQueueSize();
int getPoolSize();
boolean isShutdown();
boolean isTerminated();

// Lifecycle Management
boolean shutdown(long timeout, TimeUnit unit); // Two-phase graceful shutdown with shutdownNow fallback
boolean shutdownGracefully();                  // Convenience shutdown with 5-second timeout
```

---

## 4. Integration Status

### 4.1 Member 1 — TCP Socket Programming (**Implemented & Integrated**)
`lk.ac.uom.campuspulse.tcp.TcpCommandServer` already accepts `ConcurrencyManager` in its constructor and submits each accepted `Socket` as a `TcpClientHandler` task via `pool.submitTask(handler)`.
- Verified with real localhost TCP sockets in `ConcurrencyNetworkDemo` (4 simultaneous `StaffClient` instances on a 4-worker pool + 6-client bounded queue burst test).

### 4.2 Member 2 — UDP Networking (**Implemented & Integrated**)
`lk.ac.uom.campuspulse.udp.UdpReceiver` integrates with `ConcurrencyManager` using the following architecture:

1. **Dedicated Receive Loop & Immutable Packet Snapshots:**
   - A single loop thread blocks on `DatagramSocket.receive(packet)` and never runs validation, temperature rule checks, or callbacks inline.
   - Immediately after `receive()`, `UdpReceiver` creates an independent `byte[]` copy via `Arrays.copyOfRange(packet.getData(), packet.getOffset(), packet.getOffset() + packet.getLength())` and an immutable `sender` string (`ip:port`) before submitting the worker task. The reusable `buffer` and mutable `DatagramPacket` are never shared with worker threads.
2. **Separate TCP and UDP Pools (Rationale):**
   - `TcpCommandServer` holds worker threads for the lifetime of interactive staff `Socket` sessions (`HELLO` -> commands -> `QUIT` or idle timeout).
   - `UdpReceiver` processes short-lived, high-frequency sensor datagrams. Using a separate bounded `ConcurrencyManager` (`DEFAULT_UDP_POOL_SIZE = 4`, `DEFAULT_UDP_QUEUE_CAPACITY = 256` by default, or an externally injected UDP pool) prevents long-lived TCP staff sessions from starving sensor packet ingestion and vice versa.
3. **Pool Ownership & Lifecycle:**
   - **Internal pool (`concurrencyManager == null`):** Calling `UdpReceiver.run(port, timeoutMs, handler)` creates a dedicated `ConcurrencyManager` owned by `UdpReceiver`. On exit (including thread interruption), `UdpReceiver` closes the `DatagramSocket`, temporarily clears interrupt status to let `pool.shutdown(5, TimeUnit.SECONDS)` drain queued packets gracefully, and restores the thread's interrupt status.
   - **Externally injected pool (`concurrencyManager != null`):** Calling `UdpReceiver.run(port, timeoutMs, handler, udpPool)` or `run(..., udpPool, onBoundPort)` leaves pool ownership with the caller. `UdpReceiver` will **not** shut down an injected pool on exit.
4. **Packet Rejection & Fault Isolation:**
   - If the bounded UDP queue is full, `ConcurrencyManager.submitTask(...)` throws `RejectedExecutionException`. `UdpReceiver` catches it, logs the rejected packet and sender, and keeps the receive loop active.
   - Invalid packets (`!SensorMessageValidator.isValid(...)`) are logged and ignored inside the worker task without terminating the receiver or incrementing `failedTasks`.
   - Exceptions thrown by `validMessageHandler` increment `failedTasks` inside `ConcurrencyManager` while keeping both the worker thread and the receive loop alive.
5. **Concurrent Callback & Ordering Requirements:**
   - `validMessageHandler.accept(message)` now executes concurrently on `cp-worker-*` threads rather than sequentially on the receive thread. Callers passing a callback must make it thread-safe and avoid unsynchronized shared mutable state.
   - UDP does not guarantee packet delivery or arrival/processing order across workers. Downstream consumers storing latest room readings should compare packet sequence/timestamps before overwriting newer values.

### 4.3 Member 5 — HTTP & Web Services (**Pending Integration**)
No Java `http` package exists yet in `src/main/java/lk/ac/uom/campuspulse/`. When Member 5 implements the `HttpServer` endpoints:
1. Inject the shared TCP and/or UDP `ConcurrencyManager` instances into the HTTP health handler.
2. Read `ConcurrencyMetrics metrics = concurrencyManager.getMetrics();` on `GET /api/health`.
3. Map `poolSize`, `activeTasks`, `queuedTasks`, `completedTasks`, `failedTasks`, `rejectedTasks`, and `isShutdown` into the `services.concurrency` section expected by `src/main/resources/web/js/api.js`.

---

## 5. Demonstrations & Unit Test Coverage

### 5.1 `ConcurrencyDemo` (Simulated Workload Harness)
Verifies thread pool naming, concurrent task execution, `Callable`/`Future` handling, failure metric tracking, and graceful shutdown using simulated `Thread.sleep` workloads (no real sockets).

### 5.2 `ConcurrencyNetworkDemo` (Real TCP Socket Concurrency Harness)
Connects real `StaffClient` TCP sockets to `TcpCommandServer` on `127.0.0.1` (ephemeral port `0`) backed by a 4-worker `ConcurrencyManager`:
- **Scenario 1:** 4 simultaneous `StaffClient` connections synchronized via `CountDownLatch`, verifying 4 concurrent `cp-worker-*` threads, valid protocol replies, unique incident IDs, and zero lost updates in `IncidentRegistry`.
- **Scenario 2:** 6 concurrent `StaffClient` connections against the 4-worker pool (`Active: 4, Queued: 2`), verifying bounded queuing and clean draining to completion.
- Clearly distinguishes server pool threads (`cp-worker-*`) from client driver threads (`demo-client-harness-*`).

### 5.3 `ConcurrencyUdpDemo` (Real UDP Datagram Concurrency Harness)
Exercises the actual `UdpReceiver` with an injected 4-worker UDP `ConcurrencyManager` on an auto-allocated `127.0.0.1` UDP port (`0`):
- **Phase 1:** Sends 4 valid `SENSOR|<ROOM>|TEMP|<VALUE>|<SEQ>` datagrams, proves 4 distinct `cp-worker-*` threads process them concurrently using `CountDownLatch`, verifies payload integrity, and snapshots `ConcurrencyMetrics`.
- **Phase 2:** Sends invalid packets followed by valid packets, proving the receiver survives malformed packets, continues processing subsequent valid datagrams, and preserves caller ownership of the injected pool upon shutdown.

### 5.4 Dedicated Concurrency Unit & Integration Tests
1. **`ConcurrencyManagerTest`** (`src/test/java/lk/ac/uom/campuspulse/concurrency/ConcurrencyManagerTest.java` — JUnit Jupiter 5):
   - Covers `Runnable` and `Callable`/`Future` execution, simultaneous concurrency, fixed pool size enforcement, bounded queue enforcement, full-queue `RejectedExecutionException` accounting, survival after task failures, concurrent metrics accuracy, graceful shutdown, post-shutdown rejection, forced `shutdownNow()` cancelling queued `Future`s, interruption during shutdown, and invalid arguments.
2. **`UdpConcurrencyIntegrationTest`** (`src/test/java/lk/ac/uom/campuspulse/concurrency/UdpConcurrencyIntegrationTest.java` — JUnit Jupiter 5):
   - Covers concurrent processing of real localhost UDP packets, independent `byte[]` payload copying before receive-buffer reuse, UDP worker pool size enforcement, invalid packet survival, callback exception survival, queue-full rejection survival, internal pool shutdown on interruption, and caller ownership of externally injected pools.

---

## 6. Commands to Compile, Run Demos, and Run Unit Tests

Run all commands from the repository root (`CampusPulse`):

### Compile the Project
```powershell
mvn clean compile
```

### Run Simulated Concurrency Demo (`ConcurrencyDemo`)
```powershell
mvn exec:java
```
*(Or using standard JDK tools after compilation:)*
```powershell
java -cp target/classes lk.ac.uom.campuspulse.concurrency.ConcurrencyDemo
```

### Run Real-Network TCP Concurrency Demo (`ConcurrencyNetworkDemo`)
```powershell
mvn exec:java "-Dexec.mainClass=lk.ac.uom.campuspulse.concurrency.ConcurrencyNetworkDemo"
```
*(Or using standard JDK tools after compilation:)*
```powershell
java -cp target/classes lk.ac.uom.campuspulse.concurrency.ConcurrencyNetworkDemo
```

### Run Real-Network UDP Concurrency Demo (`ConcurrencyUdpDemo`)
```powershell
mvn exec:java "-Dexec.mainClass=lk.ac.uom.campuspulse.concurrency.ConcurrencyUdpDemo"
```
*(Or using standard JDK tools after compilation:)*
```powershell
java -cp target/classes lk.ac.uom.campuspulse.concurrency.ConcurrencyUdpDemo
```

### Run Dedicated Concurrency Unit & Integration Tests
```powershell
mvn test -Dtest=ConcurrencyManagerTest
mvn test -Dtest=UdpConcurrencyIntegrationTest
mvn test -Dtest="ConcurrencyManagerTest,UdpConcurrencyIntegrationTest"
```

### Run Full Project Test Suite
```powershell
mvn test
```

---

## 7. Remaining Limitations

- **UDP Delivery & Ordering:** UDP is connectionless and unreliable; packets can be dropped under extreme load or processed out of order across `cp-worker-*` threads. Future shared room-state updates should check sequence numbers/timestamps before overwriting state.
- **Pending HTTP Module (Member 5):** Live dashboard health reporting (`GET /api/health`) is not yet wired in Java until Member 5 adds the `http` package.
- **Standalone UDP Test Harness Verification:** `ConcurrencyUdpDemo` and `UdpConcurrencyIntegrationTest` are ready for manual execution via the Maven commands above.
