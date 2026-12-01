package lk.ac.uom.campuspulse.concurrency;

import lk.ac.uom.campuspulse.udp.UdpReceiver;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/**
 * Real-network UDP concurrency demonstration for CampusPulse (Member 4: Multithreaded Server Applications).
 * <p>
 * Exercises Member 2's actual {@link UdpReceiver} with an injected dedicated UDP {@link ConcurrencyManager}
 * using real localhost UDP datagrams.
 * <p>
 * Architecture notes:
 * <ul>
 *   <li>Uses a separate bounded worker pool dedicated to UDP datagram validation and processing,
 *       keeping it isolated from Member 1's long-lived TCP command session pool.</li>
 *   <li>The UDP pool is externally created and injected into {@link UdpReceiver}, so this caller
 *       retains ownership and performs graceful shutdown after the receiver stops.</li>
 *   <li>UDP does not guarantee datagram delivery or arrival/processing order across workers.</li>
 * </ul>
 */
public class ConcurrencyUdpDemo {

    private static final int UDP_POOL_SIZE = 4;
    private static final int UDP_QUEUE_CAPACITY = 32;
    private static final int RECEIVER_TIMEOUT_MS = 100;
    private static final long WAIT_TIMEOUT_MS = 5000L;

    private final AtomicInteger passedChecks = new AtomicInteger(0);
    private final AtomicInteger failedChecks = new AtomicInteger(0);

    public static void main(String[] args) {
        ConcurrencyUdpDemo demo = new ConcurrencyUdpDemo();
        int exitCode = demo.run();
        System.exit(exitCode);
    }

    public int run() {
        printBanner("CampusPulse - Real UDP Concurrency Verification (Member 4)");
        System.out.println("  UDP Worker Pool    : ConcurrencyManager(poolSize=" + UDP_POOL_SIZE
                + ", queueCapacity=" + UDP_QUEUE_CAPACITY + ") [Separate from TCP pool]");
        System.out.println("  Pool Ownership     : Externally injected into UdpReceiver (caller owns shutdown)");
        System.out.println("  Transport          : Real localhost UDP datagrams via UdpReceiver & DatagramSocket");
        System.out.println("  Delivery Note      : UDP does not guarantee delivery or worker processing order.");
        System.out.println("=".repeat(82));

        ConcurrencyManager udpPool = new ConcurrencyManager(UDP_POOL_SIZE, UDP_QUEUE_CAPACITY);

        AtomicInteger boundPort = new AtomicInteger(-1);
        CountDownLatch receiverReady = new CountDownLatch(1);

        // Synchronization barriers for Phase 1 concurrent execution proof
        AtomicBoolean phase1BarrierEnabled = new AtomicBoolean(true);
        CountDownLatch fourWorkersActive = new CountDownLatch(UDP_POOL_SIZE);
        CountDownLatch releasePhase1Workers = new CountDownLatch(1);

        // Phase 2 latch for the 2 valid messages sent after invalid packets
        CountDownLatch phase2ValidDone = new CountDownLatch(2);
        Set<String> phase2Expected = Set.of("SENSOR|E402|TEMP|35.5|5", "SENSOR|S105|TEMP|24.0|6");

        Map<String, String> messageWorkerMap = new ConcurrentHashMap<>();

        Thread receiverThread = new Thread(() ->
                UdpReceiver.run(
                        0, // Auto-allocate ephemeral UDP port
                        RECEIVER_TIMEOUT_MS,
                        message -> {
                            String workerName = Thread.currentThread().getName();
                            messageWorkerMap.put(message, workerName);

                            if (phase1BarrierEnabled.get()) {
                                fourWorkersActive.countDown();
                                try {
                                    releasePhase1Workers.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                }
                            } else if (phase2Expected.contains(message)) {
                                phase2ValidDone.countDown();
                            }
                        },
                        udpPool,
                        port -> {
                            boundPort.set(port);
                            receiverReady.countDown();
                        }
                ),
                "udp-receiver-loop"
        );

        boolean unexpectedError = false;

        try {
            receiverThread.start();
            boolean ready = receiverReady.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            int port = boundPort.get();
            check("UdpReceiver bound and listening on localhost port " + port, ready && port > 0);
            printMetrics("Initial UDP Pool Metrics", udpPool.getMetrics());

            InetAddress loopback = InetAddress.getLoopbackAddress();
            try (DatagramSocket senderSocket = new DatagramSocket()) {

                // ------------------------------------------------------------------
                // PHASE 1: 4 Valid UDP Datagrams Processed Concurrently
                // ------------------------------------------------------------------
                printSection("Phase 1: 4 Valid UDP Datagrams Across 4 Concurrent Workers");

                List<String> phase1Messages = List.of(
                        "SENSOR|B201|TEMP|36.8|1",
                        "SENSOR|A102|TEMP|22.5|2",
                        "SENSOR|C305|TEMP|28.4|3",
                        "SENSOR|L101|TEMP|21.9|4"
                );

                for (String msg : phase1Messages) {
                    sendUdp(senderSocket, loopback, port, msg);
                }

                boolean concurrentWorkersEngaged = fourWorkersActive.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                ConcurrencyMetrics midFlight = udpPool.getMetrics();
                printMetrics("Phase 1 Mid-Flight (Workers Engaged)", midFlight);

                check("4 UDP packets simultaneously active across worker threads",
                        concurrentWorkersEngaged && midFlight.activeTasks() == UDP_POOL_SIZE);

                // Release all 4 held workers
                phase1BarrierEnabled.set(false);
                releasePhase1Workers.countDown();

                boolean phase1Completed = awaitCondition(
                        () -> udpPool.getCompletedTaskCount() == 4 && udpPool.getActiveTaskCount() == 0,
                        WAIT_TIMEOUT_MS
                );
                ConcurrencyMetrics postPhase1 = udpPool.getMetrics();
                printMetrics("Phase 1 Post-Completion", postPhase1);

                check("All 4 Phase-1 UDP tasks completed with 0 failures",
                        phase1Completed && postPhase1.completedTasks() == 4 && postPhase1.failedTasks() == 0);

                boolean allPayloadsIntact = phase1Messages.stream().allMatch(messageWorkerMap::containsKey);
                check("All 4 Phase-1 UDP payloads preserved intact", allPayloadsIntact);

                Set<String> phase1Workers = new TreeSet<>();
                for (String msg : phase1Messages) {
                    String worker = messageWorkerMap.get(msg);
                    if (worker != null) {
                        phase1Workers.add(worker);
                    }
                }
                check("Multiple cp-worker-* threads processed Phase-1 packets (" + phase1Workers.size()
                                + " distinct: " + phase1Workers + ")",
                        phase1Workers.size() == UDP_POOL_SIZE
                                && phase1Workers.stream().allMatch(w -> w.startsWith("cp-worker-")));

                // ------------------------------------------------------------------
                // PHASE 2: Invalid Packets & Continued Valid Processing
                // ------------------------------------------------------------------
                printSection("Phase 2: Invalid Packets Rejected Safely & Receiver Continues");

                List<String> invalidMessages = List.of(
                        "CORRUPT_PACKET_NO_PIPES",
                        "SENSOR|badroom|TEMP|999.9|0"
                );
                for (String bad : invalidMessages) {
                    sendUdp(senderSocket, loopback, port, bad);
                }

                List<String> phase2Messages = List.of(
                        "SENSOR|E402|TEMP|35.5|5",
                        "SENSOR|S105|TEMP|24.0|6"
                );
                for (String good : phase2Messages) {
                    sendUdp(senderSocket, loopback, port, good);
                }

                boolean phase2Received = phase2ValidDone.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                boolean phase2Completed = awaitCondition(
                        () -> udpPool.getCompletedTaskCount() == 8
                                && udpPool.getActiveTaskCount() == 0
                                && udpPool.getQueueSize() == 0,
                        WAIT_TIMEOUT_MS
                );

                ConcurrencyMetrics postPhase2 = udpPool.getMetrics();
                printMetrics("Phase 2 Post-Completion (Valid + Invalid)", postPhase2);

                check("Receiver survived invalid packets and processed following valid packets",
                        phase2Received && phase2Completed);
                check("Invalid payloads did not invoke validMessageHandler",
                        invalidMessages.stream().noneMatch(messageWorkerMap::containsKey));
                check("All 6 valid payloads preserved intact across both phases",
                        phase2Messages.stream().allMatch(messageWorkerMap::containsKey)
                                && messageWorkerMap.size() == 6);
                check("Metrics show 8 submitted, 8 completed, 0 failed, 0 rejected",
                        postPhase2.submittedTasks() == 8
                                && postPhase2.completedTasks() == 8
                                && postPhase2.failedTasks() == 0
                                && postPhase2.rejectedTasks() == 0);
            }

            printWorkerAssignmentTable(messageWorkerMap);

        } catch (Exception e) {
            unexpectedError = true;
            failedChecks.incrementAndGet();
            System.err.printf("%n[FAIL] Unexpected exception during UDP demo: %s%n", e);
            e.printStackTrace(System.err);
        } finally {
            printSection("Cleanup & Pool Ownership Verification");
            phase1BarrierEnabled.set(false);
            releasePhase1Workers.countDown();

            receiverThread.interrupt();
            try {
                receiverThread.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }

            check("UdpReceiver loop stopped cleanly", !receiverThread.isAlive());
            check("Externally injected pool NOT shut down by UdpReceiver", !udpPool.isShutdown());

            boolean terminated = udpPool.shutdown(5, TimeUnit.SECONDS);
            ConcurrencyMetrics finalMetrics = udpPool.getMetrics();
            printMetrics("Final Post-Shutdown UDP Pool Metrics", finalMetrics);

            check("Caller shut down UDP ConcurrencyManager cleanly",
                    terminated && udpPool.isShutdown() && udpPool.isTerminated());
        }

        ConcurrencyMetrics summary = udpPool.getMetrics();
        printBanner("FINAL UDP CONCURRENCY VERIFICATION SUMMARY");
        System.out.printf("  UDP Pool Size           : %d (cp-worker-1..%d)%n", summary.poolSize(), summary.poolSize());
        System.out.printf("  Valid Packets Handled   : %d%n", messageWorkerMap.size());
        System.out.printf("  Tasks Submitted         : %d%n", summary.submittedTasks());
        System.out.printf("  Tasks Completed         : %d%n", summary.completedTasks());
        System.out.printf("  Tasks Failed / Rejected : %d / %d%n", summary.failedTasks(), summary.rejectedTasks());
        System.out.printf("  Unique Worker Threads   : %s%n", new TreeSet<>(messageWorkerMap.values()));
        System.out.printf("  Checks Passed / Failed  : %d PASSED / %d FAILED%n",
                passedChecks.get(), failedChecks.get());
        System.out.println("=".repeat(82));

        boolean allPassed = !unexpectedError && failedChecks.get() == 0;
        System.out.println(allPassed
                ? "  OVERALL RESULT: PASS — Concurrent UDP datagram processing verified."
                : "  OVERALL RESULT: FAIL — One or more UDP concurrency checks failed.");
        System.out.println("=".repeat(82));

        return allPassed ? 0 : 1;
    }

    private static void sendUdp(DatagramSocket socket, InetAddress host, int port, String message) throws IOException {
        byte[] data = message.getBytes(StandardCharsets.UTF_8);
        socket.send(new DatagramPacket(data, data.length, host, port));
    }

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

    private void printWorkerAssignmentTable(Map<String, String> messageWorkerMap) {
        System.out.println("\n  [UDP PAYLOAD & WORKER THREAD ASSIGNMENT]");
        Map<String, String> sorted = new TreeMap<>(messageWorkerMap);
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            System.out.printf("    Worker: %-12s | Validated Payload: %s%n",
                    entry.getValue(), entry.getKey());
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
}
