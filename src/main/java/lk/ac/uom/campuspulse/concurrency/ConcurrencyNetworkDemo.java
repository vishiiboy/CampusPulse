package lk.ac.uom.campuspulse.concurrency;

import lk.ac.uom.campuspulse.tcp.CommandProcessor;
import lk.ac.uom.campuspulse.tcp.Incident;
import lk.ac.uom.campuspulse.tcp.IncidentRegistry;
import lk.ac.uom.campuspulse.tcp.StaffClient;
import lk.ac.uom.campuspulse.tcp.TcpCommandServer;
import lk.ac.uom.campuspulse.tcp.TcpEventListener;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/**
 * Real-network concurrency demonstration for CampusPulse (Member 4: Multithreaded Server Applications).
 * <p>
 * Connects real {@link StaffClient} TCP sockets to Member 1's {@link TcpCommandServer},
 * which dispatches each client session to Member 4's {@link ConcurrencyManager} fixed thread pool.
 * <p>
 * IMPORTANT ARCHITECTURE DISTINCTION:
 * <ul>
 *   <li><b>Server Worker Pool ({@code cp-worker-*}):</b> Real {@link ConcurrencyManager} threads
 *       executing {@code TcpClientHandler} sessions inside {@link TcpCommandServer}.</li>
 *   <li><b>Client Demo Harness ({@code demo-client-harness-*}):</b> Temporary client-side threads
 *       created solely to drive multiple real {@link StaffClient} TCP sockets concurrently.</li>
 * </ul>
 * <p>
 * Scenarios verified:
 * <ol>
 *   <li>Four simultaneous TCP clients saturating the 4-worker pool ({@code Active: 4, Queued: 0})
 *       and handled across distinct {@code cp-worker-*} threads.</li>
 *   <li>Bounded queue &amp; throughput test: 6 concurrent TCP clients against the 4-worker pool,
 *       demonstrating 4 active workers and 2 queued client sessions draining cleanly to completion.</li>
 *   <li>Data integrity: every client receives a valid TCP response, every concurrent incident report
 *       receives a unique ID, and zero incidents are lost in {@link IncidentRegistry}.</li>
 *   <li>Clean socket/server shutdown and graceful {@link ConcurrencyManager} termination.</li>
 * </ol>
 */
public class ConcurrencyNetworkDemo {

    private static final String HOST = "127.0.0.1";
    private static final int SERVER_POOL_SIZE = 4;
    private static final int SERVER_QUEUE_CAPACITY = 16;
    private static final long WAIT_TIMEOUT_MS = 5000L;

    private final AtomicInteger passedChecks = new AtomicInteger(0);
    private final AtomicInteger failedChecks = new AtomicInteger(0);

    /** Captures the actual server-side cp-worker-* thread that processed each incident ID. */
    private final Map<String, String> incidentWorkerThreads = new ConcurrentHashMap<>();

    public static void main(String[] args) {
        ConcurrencyNetworkDemo demo = new ConcurrencyNetworkDemo();
        int exitCode = demo.run();
        System.exit(exitCode);
    }

    public int run() {
        printBanner("CampusPulse - Real TCP Concurrency Verification (Member 4)");
        System.out.println("  Server Pool        : ConcurrencyManager(poolSize=" + SERVER_POOL_SIZE
                + ", queueCapacity=" + SERVER_QUEUE_CAPACITY + ")");
        System.out.println("  Server Threads     : cp-worker-1 .. cp-worker-" + SERVER_POOL_SIZE + " (real server pool)");
        System.out.println("  Client Harness     : demo-client-harness-* (client-side socket drivers only)");
        System.out.println("  Transport          : Real localhost TCP sockets via TcpCommandServer & StaffClient");
        System.out.println("=".repeat(82));

        ConcurrencyManager concurrencyManager = new ConcurrencyManager(SERVER_POOL_SIZE, SERVER_QUEUE_CAPACITY);
        IncidentRegistry registry = new IncidentRegistry();
        CommandProcessor processor = new CommandProcessor(registry);

        // Observe server-side cp-worker-* thread execution directly inside CommandProcessor callbacks
        processor.addListener(new TcpEventListener() {
            @Override
            public void onIncidentReported(Incident incident) {
                incidentWorkerThreads.put(incident.getId(), Thread.currentThread().getName());
            }
        });

        TcpCommandServer server = new TcpCommandServer(0, concurrencyManager, processor);
        server.setVerbose(false); // Keep presentation output clean; demo prints explicit protocol traces

        List<Thread> harnessThreads = Collections.synchronizedList(new ArrayList<>());
        boolean unexpectedError = false;

        try {
            server.start();
            int port = server.getPort();

            System.out.printf("%n[SETUP] TcpCommandServer listening on %s:%d (port 0 auto-allocated)%n", HOST, port);
            printMetrics("Initial Metrics", concurrencyManager.getMetrics());

            check("Server started on valid ephemeral port (" + port + ")", server.isRunning() && port > 0);
            check("Initial pool size is " + SERVER_POOL_SIZE, concurrencyManager.getPoolSize() == SERVER_POOL_SIZE);

            // ------------------------------------------------------------------
            // SCENARIO 1: 4 Simultaneous TCP Clients on 4-Worker Pool
            // ------------------------------------------------------------------
            runSimultaneousFourClientScenario(port, concurrencyManager, server, registry, harnessThreads);

            // ------------------------------------------------------------------
            // SCENARIO 2: Bounded Queue & Throughput (6 Clients vs 4 Workers)
            // ------------------------------------------------------------------
            runBoundedQueueBurstScenario(port, concurrencyManager, server, registry, harnessThreads);

        } catch (Exception e) {
            unexpectedError = true;
            failedChecks.incrementAndGet();
            System.err.printf("%n[FAIL] Unexpected exception during demo execution: %s%n", e);
            e.printStackTrace(System.err);
        } finally {
            printSection("Cleanup & Graceful Shutdown");

            // Ensure no stray client harness threads remain active
            joinHarnessThreads(harnessThreads);

            // Stop TCP server cleanly (closes listening socket and any lingering client sockets)
            server.stop();
            check("TcpCommandServer stopped cleanly", !server.isRunning());

            // Shut down ConcurrencyManager gracefully
            boolean terminatedCleanly = concurrencyManager.shutdown(5, TimeUnit.SECONDS);
            ConcurrencyMetrics finalMetrics = concurrencyManager.getMetrics();
            printMetrics("Final Post-Shutdown Metrics", finalMetrics);

            check("ConcurrencyManager initiated shutdown", concurrencyManager.isShutdown());
            check("ConcurrencyManager terminated cleanly within timeout",
                    terminatedCleanly && concurrencyManager.isTerminated());
        }

        // ------------------------------------------------------------------
        // Final Presentation Summary
        // ------------------------------------------------------------------
        ConcurrencyMetrics summaryMetrics = concurrencyManager.getMetrics();
        printBanner("FINAL VERIFICATION SUMMARY");
        System.out.printf("  Server Pool Size        : %d (cp-worker-1..%d)%n",
                summaryMetrics.poolSize(), summaryMetrics.poolSize());
        System.out.printf("  Total TCP Connections   : %d%n", server.getTotalConnections());
        System.out.printf("  Total TCP Commands      : %d%n", server.getTotalCommands());
        System.out.printf("  Rejected Connections    : %d%n", server.getRejectedConnections());
        System.out.printf("  Tasks Submitted         : %d%n", summaryMetrics.submittedTasks());
        System.out.printf("  Tasks Completed         : %d%n", summaryMetrics.completedTasks());
        System.out.printf("  Tasks Failed            : %d%n", summaryMetrics.failedTasks());
        System.out.printf("  Incidents in Registry   : %d%n", registry.size());
        System.out.printf("  Unique Worker Threads   : %s%n", new TreeSet<>(incidentWorkerThreads.values()));
        System.out.printf("  Checks Passed / Failed  : %d PASSED / %d FAILED%n",
                passedChecks.get(), failedChecks.get());
        System.out.println("=".repeat(82));

        boolean allPassed = !unexpectedError && failedChecks.get() == 0;
        System.out.println(allPassed
                ? "  OVERALL RESULT: PASS — Real multithreaded TCP handling verified."
                : "  OVERALL RESULT: FAIL — One or more concurrency checks failed.");
        System.out.println("=".repeat(82));

        return allPassed ? 0 : 1;
    }

    /**
     * Connects 4 real TCP StaffClient instances simultaneously, synchronizes them with
     * CountDownLatch so all 4 occupy the 4 cp-worker-* server threads concurrently,
     * submits concurrent INCIDENT commands, and verifies responses, worker distribution,
     * and IncidentRegistry persistence.
     */
    private void runSimultaneousFourClientScenario(
            int port,
            ConcurrencyManager concurrencyManager,
            TcpCommandServer server,
            IncidentRegistry registry,
            List<Thread> harnessThreads) throws InterruptedException {

        printSection("Scenario 1: 4 Simultaneous TCP Clients on 4-Worker Server Pool");

        final int clientCount = 4;
        CountDownLatch allConnectedAndReady = new CountDownLatch(clientCount);
        CountDownLatch fireCommandsTogether = new CountDownLatch(1);

        String[] rooms = {"B201", "A102", "C305", "L101"};
        String[] types = {"SMOKE", "POWER", "HEAT", "MEDICAL"};
        String[] descriptions = {
                "Smoke detected near fume hood",
                "Projector power breaker tripped",
                "Server rack inlet temperature spike",
                "Minor lab injury requiring first aid"
        };

        List<ClientRunResult> results = Collections.synchronizedList(new ArrayList<>());
        List<Thread> phaseThreads = new ArrayList<>();

        for (int i = 0; i < clientCount; i++) {
            final int idx = i;
            final String staffId = "staff-0" + (idx + 1);
            final String command = String.format("INCIDENT|%s|%s|%s",
                    rooms[idx], types[idx], descriptions[idx]);

            Thread clientThread = new Thread(() -> {
                String greeting = null;
                String helloReply = null;
                String incidentReply = null;
                String quitReply = null;
                String localAddr = "-";
                String error = null;
                boolean readySignaled = false;

                try (StaffClient client = new StaffClient(HOST, port, 3000, 10_000)) {
                    localAddr = client.getLocalAddress();
                    greeting = client.getGreeting();
                    helloReply = client.send("HELLO|" + staffId);

                    // Signal that this real TCP connection is active on a server cp-worker-* thread
                    readySignaled = true;
                    allConnectedAndReady.countDown();

                    // Wait until all 4 clients are connected before firing simultaneous INCIDENT commands
                    if (!fireCommandsTogether.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                        error = "Timed out waiting for synchronized launch latch";
                    } else {
                        incidentReply = client.send(command);
                        quitReply = client.send("QUIT");
                    }
                } catch (Exception e) {
                    error = e.getClass().getSimpleName() + ": " + e.getMessage();
                    // Ensure main thread cannot deadlock if connection failed before ready signal
                    if (!readySignaled) {
                        allConnectedAndReady.countDown();
                    }
                }

                results.add(new ClientRunResult(
                        Thread.currentThread().getName(),
                        staffId,
                        localAddr,
                        greeting,
                        "HELLO|" + staffId,
                        helloReply,
                        command,
                        incidentReply,
                        quitReply,
                        error
                ));
            }, "demo-client-harness-" + (idx + 1));

            phaseThreads.add(clientThread);
            harnessThreads.add(clientThread);
            clientThread.start();
        }

        boolean allReady = allConnectedAndReady.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        check("All 4 StaffClients connected and completed HELLO handshake", allReady);

        // Wait deterministically until ConcurrencyMetrics reflects all 4 worker tasks active
        boolean fourActive = awaitCondition(
                () -> concurrencyManager.getMetrics().activeTasks() == clientCount,
                WAIT_TIMEOUT_MS
        );
        ConcurrencyMetrics midFlight = concurrencyManager.getMetrics();
        System.out.printf("  [ACTIVE CLIENTS] Server reports %d active TCP client session(s)%n",
                server.getActiveClientCount());
        printMetrics("Scenario 1 Mid-Flight (4 Concurrent Clients Held)", midFlight);

        check("4 worker threads active simultaneously (activeTasks=" + midFlight.activeTasks() + ")",
                fourActive && midFlight.activeTasks() == clientCount);
        check("Bounded queue empty while pool matches 4 clients (queuedTasks=" + midFlight.queuedTasks() + ")",
                midFlight.queuedTasks() == 0);

        // Release all 4 clients at the same instant to send INCIDENT commands concurrently
        fireCommandsTogether.countDown();

        for (Thread t : phaseThreads) {
            t.join(WAIT_TIMEOUT_MS);
            check("Client harness thread finished within timeout [" + t.getName() + "]", !t.isAlive());
        }

        // Wait deterministically for server workers to finish post-QUIT socket teardown
        boolean phaseCompleted = awaitCondition(
                () -> concurrencyManager.getMetrics().completedTasks() == clientCount
                        && concurrencyManager.getMetrics().activeTasks() == 0,
                WAIT_TIMEOUT_MS
        );

        ConcurrencyMetrics postPhase1 = concurrencyManager.getMetrics();
        printMetrics("Scenario 1 Post-Completion", postPhase1);
        check("All 4 server worker tasks completed cleanly",
                phaseCompleted && postPhase1.completedTasks() == clientCount && postPhase1.failedTasks() == 0);

        // Display real TCP protocol exchange + server worker thread mapping (order-independent)
        printClientTraceTable(results);

        Set<String> uniqueIncidentIds = new TreeSet<>();
        Set<String> distinctWorkers = new TreeSet<>();
        int validResponseCount = 0;

        for (ClientRunResult r : results) {
            if (r.error == null
                    && r.greeting != null && r.greeting.startsWith("OK|CAMPUSPULSE-TCP")
                    && r.helloReply != null && r.helloReply.startsWith("OK|WELCOME|")
                    && r.incidentReply != null && r.incidentReply.startsWith("OK|INCIDENT-")
                    && "OK|BYE".equals(r.quitReply)) {
                validResponseCount++;
                String id = r.incidentReply.substring("OK|".length());
                uniqueIncidentIds.add(id);
                String worker = incidentWorkerThreads.get(id);
                if (worker != null) {
                    distinctWorkers.add(worker);
                }
            }
        }

        check("Every client (4/4) received valid TCP responses", validResponseCount == clientCount);
        check("Concurrent reports generated 4 unique incident IDs", uniqueIncidentIds.size() == clientCount);
        check("Different cp-worker-* threads handled clients (" + distinctWorkers.size() + " distinct: " + distinctWorkers + ")",
                distinctWorkers.size() == clientCount && distinctWorkers.stream().allMatch(w -> w.startsWith("cp-worker-")));
        check("IncidentRegistry holds all 4 incidents with zero data loss", registry.size() == clientCount);

        for (String id : uniqueIncidentIds) {
            check("Registry contains persisted incident " + id, registry.find(id).isPresent());
        }
    }

    /**
     * Submits 6 concurrent TCP clients against the 4-worker pool:
     * 4 clients connect first and hold the 4 worker threads; 2 additional clients connect
     * while the pool is saturated, demonstrating bounded queue behavior (Active: 4, Queued: 2).
     * Releasing the first 4 drains the queue so all 6 complete without drops or lost incidents.
     */
    private void runBoundedQueueBurstScenario(
            int port,
            ConcurrencyManager concurrencyManager,
            TcpCommandServer server,
            IncidentRegistry registry,
            List<Thread> harnessThreads) throws InterruptedException {

        printSection("Scenario 2: Bounded Queue & Throughput (6 Concurrent Clients vs 4 Workers)");

        final long baselineCompleted = concurrencyManager.getMetrics().completedTasks();
        final int baselineIncidents = registry.size();

        final int poolOccupiers = 4;
        final int queuedClients = 2;
        final int totalBurstClients = poolOccupiers + queuedClients;

        CountDownLatch occupiersReady = new CountDownLatch(poolOccupiers);
        CountDownLatch releaseOccupiers = new CountDownLatch(1);
        CountDownLatch queuedClientsDone = new CountDownLatch(queuedClients);

        List<ClientRunResult> burstResults = Collections.synchronizedList(new ArrayList<>());
        List<Thread> burstThreads = new ArrayList<>();

        String[] burstRooms = {"E402", "S105", "B201", "A102", "C305", "L101"};
        String[] burstTypes = {"OCCUPANCY", "SECURITY", "FIRE", "OTHER", "POWER", "SMOKE"};

        // 1. Launch 4 clients that occupy all 4 cp-worker-* threads
        for (int i = 0; i < poolOccupiers; i++) {
            final int idx = i;
            final String staffId = "staff-burst-" + (idx + 1);
            final String command = String.format("INCIDENT|%s|%s|Burst test %d",
                    burstRooms[idx], burstTypes[idx], idx + 1);

            Thread t = new Thread(() -> {
                String greeting = null;
                String helloReply = null;
                String incidentReply = null;
                String quitReply = null;
                String localAddr = "-";
                String error = null;
                boolean readySignaled = false;

                try (StaffClient client = new StaffClient(HOST, port, 3000, 10_000)) {
                    localAddr = client.getLocalAddress();
                    greeting = client.getGreeting();
                    helloReply = client.send("HELLO|" + staffId);
                    readySignaled = true;
                    occupiersReady.countDown();

                    if (!releaseOccupiers.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                        error = "Timed out waiting to release worker pool";
                    } else {
                        incidentReply = client.send(command);
                        quitReply = client.send("QUIT");
                    }
                } catch (Exception e) {
                    error = e.getClass().getSimpleName() + ": " + e.getMessage();
                    if (!readySignaled) {
                        occupiersReady.countDown();
                    }
                }

                burstResults.add(new ClientRunResult(
                        Thread.currentThread().getName(),
                        staffId,
                        localAddr,
                        greeting,
                        "HELLO|" + staffId,
                        helloReply,
                        command,
                        incidentReply,
                        quitReply,
                        error
                ));
            }, "demo-client-harness-burst-" + (idx + 1));

            burstThreads.add(t);
            harnessThreads.add(t);
            t.start();
        }

        boolean occupiersConnected = occupiersReady.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        boolean poolFull = awaitCondition(
                () -> concurrencyManager.getMetrics().activeTasks() == poolOccupiers,
                WAIT_TIMEOUT_MS
        );
        check("First 4 burst clients saturated all 4 cp-worker-* threads", occupiersConnected && poolFull);

        // 2. While 4 workers are occupied, connect 2 additional clients -> queued in ConcurrencyManager
        for (int i = poolOccupiers; i < totalBurstClients; i++) {
            final int idx = i;
            final String staffId = "staff-queued-" + (idx + 1);
            final String command = String.format("INCIDENT|%s|%s|Queued burst test %d",
                    burstRooms[idx], burstTypes[idx], idx + 1);

            Thread t = new Thread(() -> {
                String greeting = null;
                String helloReply = null;
                String incidentReply = null;
                String quitReply = null;
                String localAddr = "-";
                String error = null;

                try (StaffClient client = new StaffClient(HOST, port, 5000, 10_000)) {
                    localAddr = client.getLocalAddress();
                    greeting = client.getGreeting();
                    helloReply = client.send("HELLO|" + staffId);
                    incidentReply = client.send(command);
                    quitReply = client.send("QUIT");
                } catch (Exception e) {
                    error = e.getClass().getSimpleName() + ": " + e.getMessage();
                } finally {
                    burstResults.add(new ClientRunResult(
                            Thread.currentThread().getName(),
                            staffId,
                            localAddr,
                            greeting,
                            "HELLO|" + staffId,
                            helloReply,
                            command,
                            incidentReply,
                            quitReply,
                            error
                    ));
                    queuedClientsDone.countDown();
                }
            }, "demo-client-harness-queued-" + (idx + 1));

            burstThreads.add(t);
            harnessThreads.add(t);
            t.start();
        }

        // Wait deterministically until server accepts both extra sockets and queues them in ConcurrencyManager
        boolean queueObserved = awaitCondition(
                () -> concurrencyManager.getMetrics().queuedTasks() == queuedClients
                        && concurrencyManager.getMetrics().activeTasks() == poolOccupiers,
                WAIT_TIMEOUT_MS
        );

        ConcurrencyMetrics saturatedMetrics = concurrencyManager.getMetrics();
        printMetrics("Scenario 2 Queue Saturation (4 Active + 2 Queued)", saturatedMetrics);

        check("Queue metrics observed 4 active workers and 2 queued client tasks",
                queueObserved
                        && saturatedMetrics.activeTasks() == poolOccupiers
                        && saturatedMetrics.queuedTasks() == queuedClients);

        // Release the 4 holding clients so queued clients drain onto freed cp-worker-* threads
        releaseOccupiers.countDown();

        boolean queuedFinished = queuedClientsDone.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        check("Queued TCP clients dequeued and finished after workers became available", queuedFinished);

        for (Thread t : burstThreads) {
            t.join(WAIT_TIMEOUT_MS);
            check("Burst harness thread completed [" + t.getName() + "]", !t.isAlive());
        }

        long expectedTotalCompleted = baselineCompleted + totalBurstClients;
        boolean allBurstDone = awaitCondition(
                () -> concurrencyManager.getMetrics().completedTasks() == expectedTotalCompleted
                        && concurrencyManager.getMetrics().activeTasks() == 0
                        && concurrencyManager.getMetrics().queuedTasks() == 0,
                WAIT_TIMEOUT_MS
        );

        ConcurrencyMetrics postBurst = concurrencyManager.getMetrics();
        printMetrics("Scenario 2 Post-Burst Throughput", postBurst);

        check("All 6 burst tasks completed with 0 queued and 0 failed",
                allBurstDone
                        && postBurst.completedTasks() == expectedTotalCompleted
                        && postBurst.queuedTasks() == 0
                        && postBurst.failedTasks() == 0);

        printClientTraceTable(burstResults);

        Set<String> burstIds = new TreeSet<>();
        int validBurstResponses = 0;
        for (ClientRunResult r : burstResults) {
            if (r.error == null
                    && r.greeting != null && r.greeting.startsWith("OK|CAMPUSPULSE-TCP")
                    && r.helloReply != null && r.helloReply.startsWith("OK|WELCOME|")
                    && r.incidentReply != null && r.incidentReply.startsWith("OK|INCIDENT-")
                    && "OK|BYE".equals(r.quitReply)) {
                validBurstResponses++;
                burstIds.add(r.incidentReply.substring("OK|".length()));
            }
        }

        check("All 6 burst clients received valid TCP replies", validBurstResponses == totalBurstClients);
        check("Burst reports generated 6 unique incident IDs", burstIds.size() == totalBurstClients);
        check("Total IncidentRegistry count matches all 10 reports (" + registry.size() + "/10)",
                registry.size() == baselineIncidents + totalBurstClients);
    }

    /**
     * Deterministic bounded condition wait without fragile fixed-duration sleeps.
     */
    private static boolean awaitCondition(BooleanSupplier condition, long timeoutMs) {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadlineNanos) {
                return condition.getAsBoolean();
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            if (Thread.interrupted()) {
                Thread.currentThread().interrupt();
                return condition.getAsBoolean();
            }
        }
        return true;
    }

    private static void joinHarnessThreads(List<Thread> threads) {
        List<Thread> snapshot;
        synchronized (threads) {
            snapshot = new ArrayList<>(threads);
        }
        for (Thread t : snapshot) {
            if (t.isAlive()) {
                t.interrupt();
                try {
                    t.join(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private void printClientTraceTable(List<ClientRunResult> results) {
        // Sort by staffId for deterministic, readable presentation output regardless of race order
        List<ClientRunResult> sorted = new ArrayList<>(results);
        sorted.sort((a, b) -> a.staffId.compareTo(b.staffId));

        System.out.println("\n  [TCP TRAFFIC & SERVER WORKER ASSIGNMENT]");
        for (ClientRunResult r : sorted) {
            String id = (r.incidentReply != null && r.incidentReply.startsWith("OK|"))
                    ? r.incidentReply.substring("OK|".length())
                    : "-";
            String worker = incidentWorkerThreads.getOrDefault(id, "unknown");
            System.out.printf("    Client Harness: %-28s | Server Worker: %-11s | Staff: %-14s%n",
                    r.harnessThread, worker, r.staffId);
            System.out.printf("      CMD  : %s%n", r.incidentCommand);
            System.out.printf("      RESP : %s (HELLO -> %s, QUIT -> %s)%n",
                    r.incidentReply != null ? r.incidentReply : "ERR: " + r.error,
                    r.helloReply,
                    r.quitReply);
        }
        System.out.println();
    }

    private void printMetrics(String label, ConcurrencyMetrics m) {
        System.out.printf("  [METRICS] %-44s -> %s%n", label, m);
    }

    private void check(String description, boolean passed) {
        if (passed) {
            passedChecks.incrementAndGet();
            System.out.println("  [PASS] " + description);
        } else {
            failedChecks.incrementAndGet();
            System.out.println("  [FAIL] " + description);
        }
    }

    private static void printSection(String title) {
        System.out.println("\n--- " + title + " " + "-".repeat(Math.max(4, 76 - title.length())));
    }

    private static void printBanner(String title) {
        System.out.println("\n" + "=".repeat(82));
        System.out.println("  " + title);
        System.out.println("=".repeat(82));
    }

    private record ClientRunResult(
            String harnessThread,
            String staffId,
            String localAddress,
            String greeting,
            String helloCommand,
            String helloReply,
            String incidentCommand,
            String incidentReply,
            String quitReply,
            String error
    ) {
    }
}
