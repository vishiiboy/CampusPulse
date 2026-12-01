package lk.ac.uom.campuspulse.concurrency;

import lk.ac.uom.campuspulse.udp.UdpReceiver;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UdpConcurrencyIntegrationTest {

    private static final long TIMEOUT_SECONDS = 3L;
    private static final long CONDITION_TIMEOUT_MS = 3000L;
    private static final int RECEIVER_TIMEOUT_MS = 100;

    @Test
    void processesMultipleUdpMessagesConcurrently() throws Exception {
        final int poolSize = 4;
        ConcurrencyManager udpPool = new ConcurrencyManager(poolSize, 16);
        CountDownLatch allWorkersActive = new CountDownLatch(poolSize);
        CountDownLatch releaseWorkers = new CountDownLatch(1);
        Set<String> receivedMessages = Collections.synchronizedSet(new HashSet<>());
        Set<String> workerNames = Collections.synchronizedSet(new HashSet<>());

        CountDownLatch bound = new CountDownLatch(1);
        AtomicInteger portRef = new AtomicInteger(-1);

        Thread receiverThread = new Thread(() ->
                UdpReceiver.run(
                        0,
                        RECEIVER_TIMEOUT_MS,
                        message -> {
                            receivedMessages.add(message);
                            workerNames.add(Thread.currentThread().getName());
                            allWorkersActive.countDown();
                            awaitQuietly(releaseWorkers);
                        },
                        udpPool,
                        port -> {
                            portRef.set(port);
                            bound.countDown();
                        }
                ),
                "udp-test-concurrent"
        );

        try {
            receiverThread.start();
            assertTrue(bound.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            int port = portRef.get();

            List<String> payloads = List.of(
                    "SENSOR|B201|TEMP|36.8|1",
                    "SENSOR|A102|TEMP|21.5|2",
                    "SENSOR|C305|TEMP|28.4|3",
                    "SENSOR|L101|TEMP|22.1|4"
            );

            try (DatagramSocket sender = new DatagramSocket()) {
                InetAddress loopback = InetAddress.getLoopbackAddress();
                for (String payload : payloads) {
                    send(sender, loopback, port, payload);
                }
            }

            assertTrue(allWorkersActive.await(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                    "All 4 UDP messages should execute concurrently across 4 workers");
            assertEquals(poolSize, udpPool.getActiveTaskCount());

            releaseWorkers.countDown();
            assertTrue(awaitCondition(() -> udpPool.getCompletedTaskCount() == poolSize && udpPool.getActiveTaskCount() == 0,
                    CONDITION_TIMEOUT_MS));

            assertEquals(Set.copyOf(payloads), receivedMessages);
            assertEquals(poolSize, workerNames.size());
            assertTrue(workerNames.stream().allMatch(name -> name.startsWith("cp-worker-")));
        } finally {
            releaseWorkers.countDown();
            stopReceiver(receiverThread);
            assertTrue(udpPool.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void capturesIndependentPayloadCopiesBeforeReceiveBufferReuse() throws Exception {
        ConcurrencyManager udpPool = new ConcurrencyManager(1, 10);
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch allFourProcessed = new CountDownLatch(4);
        AtomicBoolean firstMessage = new AtomicBoolean(true);
        Set<String> receivedMessages = Collections.synchronizedSet(new HashSet<>());

        CountDownLatch bound = new CountDownLatch(1);
        AtomicInteger portRef = new AtomicInteger(-1);

        Thread receiverThread = new Thread(() ->
                UdpReceiver.run(
                        0,
                        RECEIVER_TIMEOUT_MS,
                        message -> {
                            receivedMessages.add(message);
                            if (firstMessage.compareAndSet(true, false)) {
                                firstStarted.countDown();
                                awaitQuietly(releaseFirst);
                            }
                            allFourProcessed.countDown();
                        },
                        udpPool,
                        port -> {
                            portRef.set(port);
                            bound.countDown();
                        }
                ),
                "udp-test-payload-copy"
        );

        try {
            receiverThread.start();
            assertTrue(bound.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            int port = portRef.get();

            String p1 = "SENSOR|B201|TEMP|36.8|101";
            String p2 = "SENSOR|A102|TEMP|19.5|102";
            String p3 = "SENSOR|C305|TEMP|-12.34|999999";
            String p4 = "SENSOR|L101|TEMP|5.0|104";

            try (DatagramSocket sender = new DatagramSocket()) {
                InetAddress loopback = InetAddress.getLoopbackAddress();
                send(sender, loopback, port, p1);
                assertTrue(firstStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

                // While the single worker is blocked on p1, receive loop overwrites its buffer 3 times
                send(sender, loopback, port, p2);
                send(sender, loopback, port, p3);
                send(sender, loopback, port, p4);

                assertTrue(awaitCondition(() -> udpPool.getQueueSize() == 3, CONDITION_TIMEOUT_MS),
                        "Three variable-length packets should be buffered as independent copies in queue");
            }

            releaseFirst.countDown();
            assertTrue(allFourProcessed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertEquals(Set.of(p1, p2, p3, p4), receivedMessages);
        } finally {
            releaseFirst.countDown();
            stopReceiver(receiverThread);
            assertTrue(udpPool.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void enforcesUdpWorkerPoolSize() throws Exception {
        final int poolSize = 2;
        final int messageCount = 6;
        ConcurrencyManager udpPool = new ConcurrencyManager(poolSize, 16);

        CountDownLatch wave1Started = new CountDownLatch(poolSize);
        CountDownLatch releaseWave1 = new CountDownLatch(1);
        CountDownLatch allProcessed = new CountDownLatch(messageCount);
        AtomicInteger active = new AtomicInteger(0);
        AtomicInteger maxActive = new AtomicInteger(0);
        AtomicInteger seenCount = new AtomicInteger(0);
        Set<String> workerNames = Collections.synchronizedSet(new HashSet<>());

        CountDownLatch bound = new CountDownLatch(1);
        AtomicInteger portRef = new AtomicInteger(-1);

        Thread receiverThread = new Thread(() ->
                UdpReceiver.run(
                        0,
                        RECEIVER_TIMEOUT_MS,
                        message -> {
                            int now = active.incrementAndGet();
                            maxActive.accumulateAndGet(now, Math::max);
                            workerNames.add(Thread.currentThread().getName());
                            try {
                                if (seenCount.incrementAndGet() <= poolSize) {
                                    wave1Started.countDown();
                                    awaitQuietly(releaseWave1);
                                }
                            } finally {
                                active.decrementAndGet();
                                allProcessed.countDown();
                            }
                        },
                        udpPool,
                        port -> {
                            portRef.set(port);
                            bound.countDown();
                        }
                ),
                "udp-test-pool-limit"
        );

        try {
            receiverThread.start();
            assertTrue(bound.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            int port = portRef.get();

            try (DatagramSocket sender = new DatagramSocket()) {
                InetAddress loopback = InetAddress.getLoopbackAddress();
                for (int i = 1; i <= messageCount; i++) {
                    send(sender, loopback, port, "SENSOR|B201|TEMP|25.0|" + i);
                }
            }

            assertTrue(wave1Started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertTrue(awaitCondition(() -> udpPool.getQueueSize() == messageCount - poolSize, CONDITION_TIMEOUT_MS));

            releaseWave1.countDown();
            assertTrue(allProcessed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertTrue(awaitCondition(() -> udpPool.getCompletedTaskCount() == messageCount, CONDITION_TIMEOUT_MS));

            assertTrue(maxActive.get() <= poolSize);
            assertEquals(poolSize, workerNames.size());
            assertEquals(poolSize, udpPool.getPoolSize());
        } finally {
            releaseWave1.countDown();
            stopReceiver(receiverThread);
            assertTrue(udpPool.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void handlesInvalidPacketsWithoutTerminatingReceiver() throws Exception {
        ConcurrencyManager udpPool = new ConcurrencyManager(2, 16);
        CountDownLatch validReceived = new CountDownLatch(1);
        Set<String> validMessages = Collections.synchronizedSet(new HashSet<>());

        CountDownLatch bound = new CountDownLatch(1);
        AtomicInteger portRef = new AtomicInteger(-1);

        Thread receiverThread = new Thread(() ->
                UdpReceiver.run(
                        0,
                        RECEIVER_TIMEOUT_MS,
                        message -> {
                            validMessages.add(message);
                            validReceived.countDown();
                        },
                        udpPool,
                        port -> {
                            portRef.set(port);
                            bound.countDown();
                        }
                ),
                "udp-test-invalid-packets"
        );

        try {
            receiverThread.start();
            assertTrue(bound.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            int port = portRef.get();

            try (DatagramSocket sender = new DatagramSocket()) {
                InetAddress loopback = InetAddress.getLoopbackAddress();
                send(sender, loopback, port, "not-a-sensor-packet");
                send(sender, loopback, port, "SENSOR|b201|TEMP|36.8|1");
                send(sender, loopback, port, "SENSOR|B201|TEMP|120.0|1");
                send(sender, loopback, port, "SENSOR|B201|TEMP|36.8|7");
            }

            assertTrue(validReceived.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertTrue(awaitCondition(() -> udpPool.getCompletedTaskCount() == 4 && udpPool.getActiveTaskCount() == 0,
                    CONDITION_TIMEOUT_MS));

            assertEquals(Set.of("SENSOR|B201|TEMP|36.8|7"), validMessages);
            assertEquals(0, udpPool.getFailedTaskCount());
            assertTrue(receiverThread.isAlive(), "Receiver loop must stay alive after invalid packets");
        } finally {
            stopReceiver(receiverThread);
            assertTrue(udpPool.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void receiverSurvivesCallbackProcessingFailure() throws Exception {
        ConcurrencyManager udpPool = new ConcurrencyManager(1, 8);
        AtomicBoolean failFirst = new AtomicBoolean(true);
        CountDownLatch secondProcessed = new CountDownLatch(1);

        CountDownLatch bound = new CountDownLatch(1);
        AtomicInteger portRef = new AtomicInteger(-1);

        Thread receiverThread = new Thread(() ->
                UdpReceiver.run(
                        0,
                        RECEIVER_TIMEOUT_MS,
                        message -> {
                            if (failFirst.compareAndSet(true, false)) {
                                throw new RuntimeException("Simulated downstream callback error");
                            }
                            secondProcessed.countDown();
                        },
                        udpPool,
                        port -> {
                            portRef.set(port);
                            bound.countDown();
                        }
                ),
                "udp-test-callback-failure"
        );

        try {
            receiverThread.start();
            assertTrue(bound.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            int port = portRef.get();

            try (DatagramSocket sender = new DatagramSocket()) {
                InetAddress loopback = InetAddress.getLoopbackAddress();
                send(sender, loopback, port, "SENSOR|B201|TEMP|36.8|1");
                assertTrue(awaitCondition(() -> udpPool.getFailedTaskCount() == 1 && udpPool.getActiveTaskCount() == 0,
                        CONDITION_TIMEOUT_MS));

                send(sender, loopback, port, "SENSOR|A102|TEMP|22.0|2");
            }

            assertTrue(secondProcessed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertTrue(awaitCondition(() -> udpPool.getCompletedTaskCount() == 1 && udpPool.getActiveTaskCount() == 0,
                    CONDITION_TIMEOUT_MS));

            assertEquals(1, udpPool.getFailedTaskCount());
            assertEquals(1, udpPool.getCompletedTaskCount());
            assertTrue(receiverThread.isAlive());
        } finally {
            stopReceiver(receiverThread);
            assertTrue(udpPool.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void handlesQueueRejectionSafelyWithoutCrashingReceiver() throws Exception {
        ConcurrencyManager udpPool = new ConcurrencyManager(1, 1);
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch recoveryProcessed = new CountDownLatch(1);
        AtomicBoolean blockFirst = new AtomicBoolean(true);

        CountDownLatch bound = new CountDownLatch(1);
        AtomicInteger portRef = new AtomicInteger(-1);

        Thread receiverThread = new Thread(() ->
                UdpReceiver.run(
                        0,
                        RECEIVER_TIMEOUT_MS,
                        message -> {
                            if (blockFirst.compareAndSet(true, false)) {
                                firstStarted.countDown();
                                awaitQuietly(releaseFirst);
                            } else if ("SENSOR|E402|TEMP|23.0|99".equals(message)) {
                                recoveryProcessed.countDown();
                            }
                        },
                        udpPool,
                        port -> {
                            portRef.set(port);
                            bound.countDown();
                        }
                ),
                "udp-test-rejection"
        );

        try {
            receiverThread.start();
            assertTrue(bound.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            int port = portRef.get();

            try (DatagramSocket sender = new DatagramSocket()) {
                InetAddress loopback = InetAddress.getLoopbackAddress();

                // 1 active + 1 queued saturates capacity (pool=1, queue=1)
                send(sender, loopback, port, "SENSOR|B201|TEMP|30.0|1");
                assertTrue(firstStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

                send(sender, loopback, port, "SENSOR|A102|TEMP|21.0|2");
                assertTrue(awaitCondition(() -> udpPool.getQueueSize() == 1, CONDITION_TIMEOUT_MS));

                // 3rd packet triggers RejectedExecutionException inside receiver loop, which must stay alive
                send(sender, loopback, port, "SENSOR|C305|TEMP|25.0|3");
                assertTrue(awaitCondition(() -> udpPool.getRejectedTaskCount() == 1, CONDITION_TIMEOUT_MS));

                releaseFirst.countDown();
                assertTrue(awaitCondition(() -> udpPool.getCompletedTaskCount() == 2 && udpPool.getQueueSize() == 0,
                        CONDITION_TIMEOUT_MS));

                // Receiver must still accept and process subsequent packets
                send(sender, loopback, port, "SENSOR|E402|TEMP|23.0|99");
                assertTrue(recoveryProcessed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            }
        } finally {
            releaseFirst.countDown();
            stopReceiver(receiverThread);
            assertTrue(udpPool.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void shutsDownInternalPoolSafelyOnInterruption() throws Exception {
        CountDownLatch received = new CountDownLatch(1);
        CountDownLatch bound = new CountDownLatch(1);
        AtomicInteger portRef = new AtomicInteger(-1);

        Thread receiverThread = new Thread(() ->
                UdpReceiver.run(
                        0,
                        RECEIVER_TIMEOUT_MS,
                        message -> received.countDown(),
                        null, // Receiver creates and owns its internal UDP pool
                        port -> {
                            portRef.set(port);
                            bound.countDown();
                        }
                ),
                "udp-test-internal-pool"
        );

        try {
            receiverThread.start();
            assertTrue(bound.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

            try (DatagramSocket sender = new DatagramSocket()) {
                send(sender, InetAddress.getLoopbackAddress(), portRef.get(), "SENSOR|B201|TEMP|35.0|1");
            }
            assertTrue(received.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        } finally {
            stopReceiver(receiverThread);
        }

        assertFalse(receiverThread.isAlive(), "Receiver thread and its internal pool should terminate cleanly");
    }

    @Test
    void preservesCallerOwnershipOfExternallyInjectedPool() throws Exception {
        ConcurrencyManager externalPool = new ConcurrencyManager(2, 8);
        CountDownLatch received = new CountDownLatch(1);
        CountDownLatch bound = new CountDownLatch(1);
        AtomicInteger portRef = new AtomicInteger(-1);

        Thread receiverThread = new Thread(() ->
                UdpReceiver.run(
                        0,
                        RECEIVER_TIMEOUT_MS,
                        message -> received.countDown(),
                        externalPool,
                        port -> {
                            portRef.set(port);
                            bound.countDown();
                        }
                ),
                "udp-test-external-pool"
        );

        try {
            receiverThread.start();
            assertTrue(bound.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

            try (DatagramSocket sender = new DatagramSocket()) {
                send(sender, InetAddress.getLoopbackAddress(), portRef.get(), "SENSOR|L101|TEMP|22.0|1");
            }
            assertTrue(received.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

            stopReceiver(receiverThread);

            // External pool must remain open and usable by its caller after UdpReceiver exits
            assertFalse(externalPool.isShutdown());
            assertFalse(externalPool.isTerminated());

            Future<String> followUp = externalPool.submitTask(() -> "still-alive");
            assertEquals("still-alive", followUp.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        } finally {
            stopReceiver(receiverThread);
            assertTrue(externalPool.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    private static void send(DatagramSocket socket, InetAddress host, int port, String message) throws Exception {
        byte[] data = message.getBytes(StandardCharsets.UTF_8);
        socket.send(new DatagramPacket(data, data.length, host, port));
    }

    private static void stopReceiver(Thread receiverThread) throws InterruptedException {
        if (receiverThread != null && receiverThread.isAlive()) {
            receiverThread.interrupt();
            receiverThread.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean awaitCondition(BooleanSupplier condition, long timeoutMs) {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadlineNanos) {
                return condition.getAsBoolean();
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
            if (Thread.interrupted()) {
                Thread.currentThread().interrupt();
                return condition.getAsBoolean();
            }
        }
        return true;
    }
}
