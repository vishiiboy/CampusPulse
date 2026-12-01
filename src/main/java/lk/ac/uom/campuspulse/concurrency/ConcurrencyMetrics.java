package lk.ac.uom.campuspulse.concurrency;

/**
 * Immutable snapshot of runtime metrics for the CampusPulse ConcurrencyManager.
 * <p>
 * Provides thread-safe observability into task execution, worker utilization,
 * rejection/cancellation counters, and lifecycle status for the central server engine (Member 4).
 *
 * @param submittedTasks number of tasks accepted into the executor (excludes rejected submissions)
 * @param completedTasks number of accepted tasks that finished normally without exception or cancellation
 * @param failedTasks    number of accepted tasks that threw an uncaught exception during execution
 * @param activeTasks    number of tasks currently executing on worker threads
 * @param queuedTasks    number of accepted tasks currently waiting in the bounded queue
 * @param poolSize       configured fixed worker thread count
 * @param isShutdown     whether shutdown has been initiated
 * @param isTerminated   whether all tasks and worker threads have terminated
 * @param rejectedTasks  number of task submissions rejected (queue full or after shutdown)
 * @param cancelledTasks number of queued tasks cancelled during forced shutdown ({@code shutdownNow})
 */
public record ConcurrencyMetrics(
        long submittedTasks,
        long completedTasks,
        long failedTasks,
        long activeTasks,
        int queuedTasks,
        int poolSize,
        boolean isShutdown,
        boolean isTerminated,
        long rejectedTasks,
        long cancelledTasks
) {
    /**
     * Backward-compatible constructor preserving callers that supply the original 8 fields.
     */
    public ConcurrencyMetrics(
            long submittedTasks,
            long completedTasks,
            long failedTasks,
            long activeTasks,
            int queuedTasks,
            int poolSize,
            boolean isShutdown,
            boolean isTerminated
    ) {
        this(submittedTasks, completedTasks, failedTasks, activeTasks,
                queuedTasks, poolSize, isShutdown, isTerminated, 0L, 0L);
    }

    @Override
    public String toString() {
        return String.format(
                "ConcurrencyMetrics[Pool: %d, Active: %d, Queued: %d | Submitted: %d, Completed: %d, Failed: %d, Rejected: %d, Cancelled: %d | Shutdown: %b, Terminated: %b]",
                poolSize, activeTasks, queuedTasks, submittedTasks, completedTasks, failedTasks, rejectedTasks, cancelledTasks, isShutdown, isTerminated
        );
    }
}
