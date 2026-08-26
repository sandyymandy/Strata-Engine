package engine.strata.client.render.mesh;

import java.util.concurrent.atomic.AtomicLong;

// ===============================================================
// MeshLosses
// ===============================================================

/**
 * Where mesh requests go when they produce nothing.
 *
 * <p>Six places drop a request without a trace: three in {@link ChunkMeshBuilder} before
 * it is queued, three in {@link ChunkMesher} after it is taken. A chunk the client holds
 * and never draws has passed through one of them, and until now which one was a matter of
 * argument. Counters rather than log lines because these fire thousands of times a second
 * on the mesh workers; the totals are printed by whoever is already reporting.
 */
public final class MeshLosses {

    /** Requested or taken, but the chunk is no longer in the manager. */
    public static final AtomicLong MISSING = new AtomicLong();

    /** The chunk exists but has no contents yet. */
    public static final AtomicLong NOT_GENERATED = new AtomicLong();

    /** Skipped because GPU occlusion had evicted it. */
    public static final AtomicLong HIDDEN = new AtomicLong();

    /** Already unloaded when the worker picked it up. */
    public static final AtomicLong RELEASED_BEFORE = new AtomicLong();

    /** Unloaded while its geometry was being built. */
    public static final AtomicLong RELEASED_DURING = new AtomicLong();

    private MeshLosses() {
    }

    /** @return a one-line snapshot, for a caller already reporting something. */
    public static String summary() {
        return "missing=" + MISSING.get()
                + " ungenerated=" + NOT_GENERATED.get()
                + " hidden=" + HIDDEN.get()
                + " releasedBefore=" + RELEASED_BEFORE.get()
                + " releasedDuring=" + RELEASED_DURING.get();
    }
}
