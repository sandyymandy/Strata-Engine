package engine.strata.common.util;

// ===============================================================
// WorkerCounts
// ===============================================================

/**
 * How many threads each background pool gets.
 *
 * <p>In one place because the pools are not independent: they run at the same time, on the
 * same machine, competing with the render thread and the server tick. Sized separately at
 * each site they would each look reasonable and together oversubscribe the machine, which
 * costs more in contention than the extra threads win.
 *
 * <p>The reserved cores are the ones that must not wait for a background worker to yield:
 * the render thread, which owns frame time, and the server tick, which owns simulation
 * rate. Everything else is shared out between generation and meshing.
 */
public final class WorkerCounts {

    /** Threads kept clear for the render thread and the server tick. */
    private static final int RESERVED = 2;

    /**
     * Upper bound per pool.
     *
     * <p>Both pools are memory-bound rather than compute-bound past a handful of threads
     * &mdash; meshing walks chunk storage and generation samples a noise field, and both
     * saturate memory bandwidth well before they saturate a large core count. A cap keeps
     * a 32-thread machine from spawning workers that only contend with each other.
     */
    private static final int MAX_PER_POOL = 6;

    private WorkerCounts() {
    }

    /**
     * @return threads for the chunk mesh pool. Meshing is the heavier of the two and is
     *         what the player waits on to see terrain, so it gets the larger share.
     */
    public static int meshWorkers() {
        return override("strata.workers.mesh", clamp(available() * 2 / 3));
    }

    /**
     * @return threads for the chunk generation pool. Smaller than the mesh pool because
     *         generation feeds it: outrunning the meshers only fills a queue.
     */
    public static int generationWorkers() {
        return override("strata.workers.gen", clamp(available() / 3));
    }

    /**
     * Lets a run pin a pool size, which is how the defaults above were chosen: the only
     * way to know whether a pool helps is to run the same world at one thread and at
     * several and compare. {@code -Dstrata.workers.mesh=1}.
     */
    private static int override(String property, int fallback) {
        String setting = System.getProperty(property);
        if (setting == null || setting.isBlank()) {
            return fallback;
        }
        try {
            return Math.max(1, Integer.parseInt(setting.trim()));
        } catch (NumberFormatException malformed) {
            return fallback;
        }
    }

    private static int available() {
        return Math.max(1, Runtime.getRuntime().availableProcessors() - RESERVED);
    }

    private static int clamp(int count) {
        return Math.max(1, Math.min(MAX_PER_POOL, count));
    }
}
