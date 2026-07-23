package engine.helios.physics.threading;

import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;

// ===============================================================
// PhysicsExecutor
// ===============================================================

/**
 * The thread pool that drives parallel phases of the physics step.
 *
 * <p>Uses a {@link ForkJoinPool} with
 * {@code max(1, availableProcessors() - 2)} workers — reserving one core for
 * the main/game thread and one for the render thread so physics never starves
 * either.
 *
 * <p>All parallel phases (body integration, dynamic body step) submit
 * independent tasks through {@link #invokeAll}. Tasks within a parallel phase
 * are data-independent by design: the block shape cache is read-only during
 * integration, and each body writes only to its own state. No locks are needed
 * between workers within a phase.
 */
public final class PhysicsExecutor {

    private static final Logger LOG = CoreLogger.get(PhysicsExecutor.class);

    private final ForkJoinPool pool;
    private final int workerCount;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    public PhysicsExecutor() {
        this.workerCount = Math.max(1, Runtime.getRuntime().availableProcessors() - 2);
        this.pool = new ForkJoinPool(workerCount,
                ForkJoinPool.defaultForkJoinWorkerThreadFactory,
                null,   // uncaught exception handler — let ForkJoin default handle it
                true);  // asyncMode = FIFO submission order
        LOG.info("[PhysicsExecutor] - Init - {} worker threads", workerCount);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Task submission
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Submits a list of {@link Runnable} tasks to the pool and blocks until all
     * complete. Tasks run in parallel across available workers; any unchecked
     * exception thrown by a task propagates as a {@link RuntimeException}.
     *
     * <p>Calling this from a ForkJoinWorkerThread (i.e. from within another
     * pool task) triggers work-stealing rather than blocking, so nesting is safe.
     *
     * @param tasks the tasks to run in parallel.
     */
    public void invokeAll(List<Runnable> tasks) {
        if (tasks.isEmpty()) return;
        if (tasks.size() == 1) {
            tasks.get(0).run();
            return;
        }
        ForkJoinTask<?>[] forks = new ForkJoinTask<?>[tasks.size()];
        for (int i = 0; i < tasks.size(); i++) {
            forks[i] = pool.submit(tasks.get(i));
        }
        for (ForkJoinTask<?> t : forks) {
            t.join();
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Lifecycle
    // ═══════════════════════════════════════════════════════════════════════

    /** @return number of worker threads in the pool. */
    public int workerCount() {
        return workerCount;
    }

    /** Shuts down the pool. Blocks until all in-flight tasks complete. */
    public void shutdown() {
        pool.shutdown();
        LOG.info("[PhysicsExecutor] - Shutdown - Thread pool released");
    }
}
