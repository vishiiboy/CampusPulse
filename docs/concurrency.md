# CampusPulse Concurrency Foundation

**Network Programming – Assignment 02 | Member 4: Multithreaded Server Applications**  
**Package:** `lk.ac.uom.campuspulse.concurrency`

---

## 1. Overview & Architecture

In CampusPulse, concurrent server workloads arrive from multiple network modules:
- **TCP staff command sessions (Member 1 — integrated):** `TcpCommandServer` accepts connections and dispatches each `TcpClientHandler` onto `ConcurrencyManager`.
- **UDP sensor datagrams (Member 2 — pending integration):** `UdpReceiver` can offload packet parsing, validation, and rule checks onto `ConcurrencyManager`.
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

### 4.2 Member 2 — UDP Networking (**Pending Integration**)
`lk.ac.uom.campuspulse.udp.UdpReceiver` currently receives and processes valid messages synchronously inside its receive loop. To integrate with Member 4's concurrency engine:
1. Pass a `ConcurrencyManager` instance into the UDP receiver component.
2. Copy the received datagram bytes (`Arrays.copyOfRange(packet.getData(), packet.getOffset(), packet.getOffset() + packet.getLength())`) before submitting to `concurrencyManager.submitTask(...)`, because `UdpReceiver` reuses its receive buffer across `socket.receive(...)` calls.
3. Offload `SensorMessageValidator`, `TemperatureRule` evaluation, and shared state updates onto `cp-worker-*` threads so the `DatagramSocket` receive loop stays free to drain incoming packets.

### 4.3 Member 5 — HTTP & Web Services (**Pending Integration**)
No Java `http` package exists yet in `src/main/java/lk/ac/uom/campuspulse/`. When Member 5 implements the `HttpServer` endpoints:
1. Inject the shared `ConcurrencyManager` into the HTTP health handler.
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

### 5.3 Dedicated Unit Tests (`ConcurrencyManagerTest`)
Located at `src/test/java/lk/ac/uom/campuspulse/concurrency/ConcurrencyManagerTest.java` (JUnit Jupiter 5):
1. `Runnable` execution on `cp-worker-*` threads.
2. `Callable<T>` execution and bounded `Future.get()` retrieval.
3. Simultaneous execution across multiple workers using `CountDownLatch`.
4. Fixed worker pool size enforcement.
5. Bounded queue capacity enforcement.
6. `RejectedExecutionException` when queue is full and consistent `rejectedTasks` accounting.
7. Subsequent `Runnable` and `Callable` execution surviving prior task failures.
8. Accurate `ConcurrencyMetrics` counts after concurrent success and failure completion.
9. Graceful shutdown draining queued tasks and supporting safe repeated `shutdown()` calls.
10. Rejection of new `Runnable` and `Callable` submissions after shutdown.
11. Forced shutdown (`shutdownNow` fallback) cancelling queued `Callable` `Future`s (`CancellationException`) and terminating cleanly.
12. Interruption during `shutdown()` triggering `shutdownNow()`, cancelling queued `Future`s, and preserving the calling thread's interrupt status.
13. Invalid constructor and method arguments (`IllegalArgumentException` / `NullPointerException`).

*(Note: New JUnit tests in `ConcurrencyManagerTest` have been written and are ready for manual execution via Maven.)*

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

### Run Dedicated Concurrency Unit Tests
```powershell
mvn test -Dtest=ConcurrencyManagerTest
```

### Run Full Project Test Suite
```powershell
mvn test
```
