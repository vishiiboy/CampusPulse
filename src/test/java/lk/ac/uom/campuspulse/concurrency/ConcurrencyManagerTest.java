package lk.ac.uom.campuspulse.concurrency;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConcurrencyManagerTest {

    private static final long TIMEOUT_SECONDS = 3L;
    private static final long CONDITION_TIMEOUT_MS = 3000L;

    @Test
    void executesRunnableTaskOnWorkerThread() throws Exception {
        ConcurrencyManager manager = new ConcurrencyManager(2, 8);
        try {
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<String> threadName = new AtomicReference<>();

            manager.submitTask(() -> {
                threadName.set(Thread.currentThread().getName());
                done.countDown();
            });

            assertTrue(done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "Runnable should complete within timeout");
            assertTrue(threadName.get() != null && threadName.get().startsWith("cp-worker-"),
                    "Task should run on a cp-worker-* thread");
            assertTrue(awaitCondition(() -> manager.getCompletedTaskCount() == 1 && manager.getActiveTaskCount() == 0,
                    CONDITION_TIMEOUT_MS));

            ConcurrencyMetrics metrics = manager.getMetrics();
            assertEquals(1, metrics.submittedTasks());
            assertEquals(1, metrics.completedTasks());
            assertEquals(0, metrics.failedTasks());
            assertEquals(0, metrics.rejectedTasks());
        } finally {
            assertTrue(manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void executesCallableTaskAndReturnsFutureResult() throws Exception {
        ConcurrencyManager manager = new ConcurrencyManager(2, 8);
        try {
            Future<String> future = manager.submitTask(() -> "ROOM-B201-OK:" + Thread.currentThread().getName());

            String result = future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertTrue(future.isDone());
            assertFalse(future.isCancelled());
            assertTrue(result.startsWith("ROOM-B201-OK:cp-worker-"));

            assertTrue(awaitCondition(() -> manager.getCompletedTaskCount() == 1 && manager.getActiveTaskCount() == 0,
                    CONDITION_TIMEOUT_MS));
            assertEquals(1, manager.getSubmittedTaskCount());
            assertEquals(0, manager.getFailedTaskCount());
        } finally {
            assertTrue(manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void executesMultipleTasksConcurrentlyAcrossWorkers() throws Exception {
        final int poolSize = 3;
        ConcurrencyManager manager = new ConcurrencyManager(poolSize, 10);
        CountDownLatch allStarted = new CountDownLatch(poolSize);
        CountDownLatch release = new CountDownLatch(1);

        try {
            Set<String> workerThreads = Collections.synchronizedSet(new HashSet<>());

            for (int i = 0; i < poolSize; i++) {
                manager.submitTask(() -> {
                    workerThreads.add(Thread.currentThread().getName());
                    allStarted.countDown();
                    try {
                        release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }

            // All 3 tasks must reach the barrier simultaneously; sequential execution would deadlock here
            assertTrue(allStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS),
                    "All 3 tasks should execute concurrently");
            assertEquals(poolSize, workerThreads.size());
            assertEquals(poolSize, manager.getActiveTaskCount());
        } finally {
            release.countDown();
            assertTrue(manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void enforcesFixedWorkerPoolSize() throws Exception {
        final int fixedPoolSize = 2;
        final int totalTasks = 6;
        ConcurrencyManager manager = new ConcurrencyManager(fixedPoolSize, 16);

        CountDownLatch firstWaveStarted = new CountDownLatch(fixedPoolSize);
        CountDownLatch releaseFirstWave = new CountDownLatch(1);
        CountDownLatch allFinished = new CountDownLatch(totalTasks);
        AtomicInteger concurrentActive = new AtomicInteger(0);
        AtomicInteger maxObservedConcurrent = new AtomicInteger(0);
        Set<String> distinctWorkers = Collections.synchronizedSet(new HashSet<>());

        try {
            for (int i = 0; i < totalTasks; i++) {
                final int idx = i;
                manager.submitTask(() -> {
                    int nowActive = concurrentActive.incrementAndGet();
                    maxObservedConcurrent.accumulateAndGet(nowActive, Math::max);
                    distinctWorkers.add(Thread.currentThread().getName());

                    try {
                        if (idx < fixedPoolSize) {
                            firstWaveStarted.countDown();
                            releaseFirstWave.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        concurrentActive.decrementAndGet();
                        allFinished.countDown();
                    }
                });
            }

            assertTrue(firstWaveStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertTrue(awaitCondition(() -> manager.getQueueSize() == totalTasks - fixedPoolSize,
                    CONDITION_TIMEOUT_MS));
            assertEquals(fixedPoolSize, manager.getActiveTaskCount());

            releaseFirstWave.countDown();
            assertTrue(allFinished.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

            assertTrue(maxObservedConcurrent.get() <= fixedPoolSize,
                    "Active concurrent executions must never exceed fixed pool size");
            assertEquals(fixedPoolSize, distinctWorkers.size(),
                    "Only fixed pool size worker threads should be created");
            assertEquals(fixedPoolSize, manager.getPoolSize());
        } finally {
            releaseFirstWave.countDown();
            assertTrue(manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void enforcesBoundedQueueCapacity() throws Exception {
        ConcurrencyManager manager = new ConcurrencyManager(2, 2);
        CountDownLatch workersBusy = new CountDownLatch(2);
        CountDownLatch releaseWorkers = new CountDownLatch(1);
        CountDownLatch allDone = new CountDownLatch(4);

        try {
            for (int i = 0; i < 2; i++) {
                manager.submitTask(() -> {
                    workersBusy.countDown();
                    try {
                        releaseWorkers.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        allDone.countDown();
                    }
                });
            }

            assertTrue(workersBusy.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertTrue(awaitCondition(() -> manager.getActiveTaskCount() == 2, CONDITION_TIMEOUT_MS));

            // Fill bounded queue (capacity = 2)
            for (int i = 0; i < 2; i++) {
                manager.submitTask(allDone::countDown);
            }

            ConcurrencyMetrics saturated = manager.getMetrics();
            assertEquals(2, saturated.activeTasks());
            assertEquals(2, saturated.queuedTasks());
            assertEquals(4, saturated.submittedTasks());

            releaseWorkers.countDown();
            assertTrue(allDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertTrue(awaitCondition(() -> manager.getCompletedTaskCount() == 4 && manager.getQueueSize() == 0,
                    CONDITION_TIMEOUT_MS));
        } finally {
            releaseWorkers.countDown();
            assertTrue(manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void throwsRejectedExecutionExceptionWhenQueueIsFullAndCountsConsistent() throws Exception {
        ConcurrencyManager manager = new ConcurrencyManager(1, 2);
        CountDownLatch workerBusy = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        CountDownLatch acceptedDone = new CountDownLatch(3);

        try {
            // 1 running task
            manager.submitTask(() -> {
                workerBusy.countDown();
                try {
                    releaseWorker.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    acceptedDone.countDown();
                }
            });
            assertTrue(workerBusy.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertTrue(awaitCondition(() -> manager.getActiveTaskCount() == 1, CONDITION_TIMEOUT_MS));

            // 2 queued tasks (queue capacity = 2)
            manager.submitTask(acceptedDone::countDown);
            manager.submitTask(() -> {
                acceptedDone.countDown();
                return "queued-2";
            });

            assertEquals(2, manager.getQueueSize());

            // 4th Runnable and 5th Callable exceed queue capacity and must be rejected
            assertThrows(RejectedExecutionException.class, () -> manager.submitTask(() -> {}));
            assertThrows(RejectedExecutionException.class, () -> manager.submitTask(() -> "overflow"));

            ConcurrencyMetrics metricsAfterReject = manager.getMetrics();
            assertEquals(3, metricsAfterReject.submittedTasks(),
                    "Rejected submissions must not remain counted as accepted submittedTasks");
            assertEquals(2, metricsAfterReject.rejectedTasks());
            assertEquals(0, metricsAfterReject.failedTasks(),
                    "Queue rejection should be counted under rejectedTasks, not failedTasks");

            releaseWorker.countDown();
            assertTrue(acceptedDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertTrue(awaitCondition(() -> manager.getCompletedTaskCount() == 3 && manager.getActiveTaskCount() == 0,
                    CONDITION_TIMEOUT_MS));
        } finally {
            releaseWorker.countDown();
            assertTrue(manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void executesSubsequentTasksAfterTaskFailure() throws Exception {
        ConcurrencyManager manager = new ConcurrencyManager(1, 4);
        try {
            // 1. Failing Runnable
            manager.submitTask(() -> {
                throw new RuntimeException("Simulated runnable failure");
            });

            assertTrue(awaitCondition(() -> manager.getFailedTaskCount() == 1 && manager.getActiveTaskCount() == 0,
                    CONDITION_TIMEOUT_MS));

            // 2. Failing Callable
            Future<String> failingFuture = manager.submitTask((Callable<String>) () -> {
                throw new IllegalStateException("Simulated callable failure");
            });
            ExecutionException ex = assertThrows(ExecutionException.class,
                    () -> failingFuture.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertInstanceOf(IllegalStateException.class, ex.getCause());
            assertTrue(awaitCondition(() -> manager.getFailedTaskCount() == 2 && manager.getActiveTaskCount() == 0,
                    CONDITION_TIMEOUT_MS));

            // 3. Subsequent Runnable and Callable on the same single-worker pool must succeed
            CountDownLatch nextRunnableDone = new CountDownLatch(1);
            manager.submitTask(nextRunnableDone::countDown);
            Future<Integer> nextCallable = manager.submitTask(() -> 42);

            assertTrue(nextRunnableDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertEquals(42, nextCallable.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));

            assertTrue(awaitCondition(() -> manager.getCompletedTaskCount() == 2 && manager.getActiveTaskCount() == 0,
                    CONDITION_TIMEOUT_MS));
            ConcurrencyMetrics metrics = manager.getMetrics();
            assertEquals(4, metrics.submittedTasks());
            assertEquals(2, metrics.completedTasks());
            assertEquals(2, metrics.failedTasks());
            assertEquals(0, metrics.rejectedTasks());
        } finally {
            assertTrue(manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void reportsAccurateMetricsAfterConcurrentCompletion() throws Exception {
        final int poolSize = 4;
        final int runnableSuccessCount = 6;
        final int callableSuccessCount = 4;
        final int failureCount = 2;
        final int totalCount = runnableSuccessCount + callableSuccessCount + failureCount;

        ConcurrencyManager manager = new ConcurrencyManager(poolSize, 20);
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < runnableSuccessCount; i++) {
                manager.submitTask(() -> awaitQuietly(gate));
            }
            for (int i = 0; i < callableSuccessCount; i++) {
                final int val = i;
                futures.add(manager.submitTask(() -> {
                    awaitQuietly(gate);
                    return val;
                }));
            }
            for (int i = 0; i < failureCount; i++) {
                manager.submitTask(() -> {
                    awaitQuietly(gate);
                    throw new RuntimeException("Intentional failure");
                });
            }

            gate.countDown();

            for (int i = 0; i < futures.size(); i++) {
                assertEquals(i, futures.get(i).get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            }

            assertTrue(awaitCondition(() ->
                            manager.getCompletedTaskCount() + manager.getFailedTaskCount() == totalCount
                                    && manager.getActiveTaskCount() == 0
                                    && manager.getQueueSize() == 0,
                    CONDITION_TIMEOUT_MS));

            ConcurrencyMetrics metrics = manager.getMetrics();
            assertEquals(totalCount, metrics.submittedTasks());
            assertEquals(runnableSuccessCount + callableSuccessCount, metrics.completedTasks());
            assertEquals(failureCount, metrics.failedTasks());
            assertEquals(0, metrics.rejectedTasks());
            assertEquals(0, metrics.cancelledTasks());
            assertEquals(0, metrics.activeTasks());
            assertEquals(0, metrics.queuedTasks());
            assertEquals(poolSize, metrics.poolSize());
        } finally {
            gate.countDown();
            assertTrue(manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void performsGracefulShutdownAllowingQueuedTasksToComplete() throws Exception {
        ConcurrencyManager manager = new ConcurrencyManager(2, 8);
        CountDownLatch activeStarted = new CountDownLatch(2);
        CountDownLatch allowFinish = new CountDownLatch(1);
        CountDownLatch allTasksFinished = new CountDownLatch(4);

        try {
            for (int i = 0; i < 2; i++) {
                manager.submitTask(() -> {
                    activeStarted.countDown();
                    try {
                        allowFinish.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        allTasksFinished.countDown();
                    }
                });
            }

            assertTrue(activeStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

            // Queue 2 more tasks before initiating graceful shutdown
            manager.submitTask(allTasksFinished::countDown);
            Future<String> queuedCallable = manager.submitTask(() -> {
                allTasksFinished.countDown();
                return "drained-cleanly";
            });

            // Release active tasks only after shutdown() has been invoked
            Thread releaser = new Thread(() -> {
                awaitCondition(manager::isShutdown, CONDITION_TIMEOUT_MS);
                allowFinish.countDown();
            }, "test-shutdown-releaser");
            releaser.start();

            boolean terminated = manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            releaser.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));

            assertTrue(terminated, "Graceful shutdown should terminate cleanly once tasks drain");
            assertTrue(manager.isShutdown());
            assertTrue(manager.isTerminated());
            assertTrue(allTasksFinished.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertEquals("drained-cleanly", queuedCallable.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));

            ConcurrencyMetrics finalMetrics = manager.getMetrics();
            assertEquals(4, finalMetrics.completedTasks());
            assertEquals(0, finalMetrics.cancelledTasks());
            assertTrue(finalMetrics.isShutdown());
            assertTrue(finalMetrics.isTerminated());

            // Repeated shutdown call after termination must behave safely and return true
            assertTrue(manager.shutdown(1, TimeUnit.SECONDS));
        } finally {
            allowFinish.countDown();
            manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void rejectsNewSubmissionsAfterShutdown() throws Exception {
        ConcurrencyManager manager = new ConcurrencyManager(2, 4);
        try {
            assertTrue(manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertTrue(manager.isShutdown());
            assertTrue(manager.isTerminated());

            assertThrows(RejectedExecutionException.class, () -> manager.submitTask(() -> {}));
            assertThrows(RejectedExecutionException.class, () -> manager.submitTask(() -> "after-shutdown"));

            ConcurrencyMetrics metrics = manager.getMetrics();
            assertEquals(0, metrics.submittedTasks());
            assertEquals(2, metrics.rejectedTasks());
            assertEquals(0, metrics.failedTasks());
        } finally {
            assertTrue(manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void forcedShutdownCancelsQueuedFuturesAndTerminates() throws Exception {
        ConcurrencyManager manager = new ConcurrencyManager(1, 4);
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch blockUntilInterrupted = new CountDownLatch(1);

        try {
            manager.submitTask(() -> {
                workerStarted.countDown();
                try {
                    blockUntilInterrupted.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });

            assertTrue(workerStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertTrue(awaitCondition(() -> manager.getActiveTaskCount() == 1, CONDITION_TIMEOUT_MS));

            Future<String> queued1 = manager.submitTask(() -> "queued-1");
            Future<String> queued2 = manager.submitTask(() -> "queued-2");

            assertTrue(awaitCondition(() -> manager.getQueueSize() == 2, CONDITION_TIMEOUT_MS));

            // Short timeout expires while task 1 is blocked, triggering shutdownNow() and cancelling queued Futures
            boolean terminated = manager.shutdown(25, TimeUnit.MILLISECONDS);

            assertTrue(terminated, "Forced shutdown should interrupt blocked worker and terminate");
            assertTrue(manager.isShutdown());
            assertTrue(manager.isTerminated());

            assertTrue(queued1.isDone(), "Queued Future 1 must be marked done on forced shutdown");
            assertTrue(queued1.isCancelled(), "Queued Future 1 must be marked cancelled on forced shutdown");
            assertThrows(CancellationException.class, () -> queued1.get(1, TimeUnit.SECONDS));

            assertTrue(queued2.isDone(), "Queued Future 2 must be marked done on forced shutdown");
            assertTrue(queued2.isCancelled(), "Queued Future 2 must be marked cancelled on forced shutdown");
            assertThrows(CancellationException.class, () -> queued2.get(1, TimeUnit.SECONDS));

            assertEquals(2, manager.getCancelledTaskCount());
            assertEquals(2, manager.getMetrics().cancelledTasks());
        } finally {
            blockUntilInterrupted.countDown();
            assertTrue(manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void handlesInterruptionDuringShutdownAndPreservesInterruptStatus() throws Exception {
        ConcurrencyManager manager = new ConcurrencyManager(1, 4);
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch blockUntilInterrupted = new CountDownLatch(1);

        try {
            manager.submitTask(() -> {
                workerStarted.countDown();
                try {
                    blockUntilInterrupted.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(workerStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

            Future<String> queued = manager.submitTask(() -> "queued");
            assertTrue(awaitCondition(() -> manager.getQueueSize() == 1, CONDITION_TIMEOUT_MS));

            Thread.currentThread().interrupt();
            manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS);

            assertTrue(Thread.interrupted(), "Interrupted flag must be preserved after interrupted shutdown");
            assertTrue(manager.isShutdown());
            assertTrue(queued.isCancelled());
            assertThrows(CancellationException.class, () -> queued.get(1, TimeUnit.SECONDS));
        } finally {
            Thread.interrupted(); // Ensure test runner thread is never left interrupted
            blockUntilInterrupted.countDown();
            assertTrue(manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    @Test
    void rejectsInvalidConstructorAndMethodArguments() {
        assertThrows(IllegalArgumentException.class, () -> new ConcurrencyManager(0));
        assertThrows(IllegalArgumentException.class, () -> new ConcurrencyManager(-3));
        assertThrows(IllegalArgumentException.class, () -> new ConcurrencyManager(2, 0));
        assertThrows(IllegalArgumentException.class, () -> new ConcurrencyManager(2, -10));

        ConcurrencyManager manager = new ConcurrencyManager(1, 2);
        try {
            assertThrows(NullPointerException.class, () -> manager.submitTask((Runnable) null));
            assertThrows(NullPointerException.class, () -> manager.submitTask((Callable<String>) null));
            assertThrows(NullPointerException.class, () -> manager.shutdown(1, null));
            assertThrows(IllegalArgumentException.class, () -> manager.shutdown(-1, TimeUnit.SECONDS));
            assertEquals(0, manager.getSubmittedTaskCount());
            assertEquals(0, manager.getRejectedTaskCount());
        } finally {
            assertTrue(manager.shutdown(TIMEOUT_SECONDS, TimeUnit.SECONDS));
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
