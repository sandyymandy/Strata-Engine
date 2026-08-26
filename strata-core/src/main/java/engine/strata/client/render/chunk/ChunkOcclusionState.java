package engine.strata.client.render.chunk;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongPredicate;

// ===============================================================
// ChunkOcclusionState
// ===============================================================

/**
 * Which chunks the GPU occlusion pass has proven invisible, keyed by packed chunk
 * position.
 *
 * <p>A chunk sealed behind nearer terrain costs nothing to draw &mdash; the
 * occlusion pass already rejects it &mdash; but it still costs arena memory to keep
 * resident and mesh-worker time to rebuild whenever a neighbour changes. Once the
 * occlusion readback has confirmed the same chunk hidden for a sustained run of
 * frames, its mesh is evicted and it is recorded here, and the mesher skips it until
 * the renderer sees it become a render candidate again.
 *
 * <p>This is deliberately not stored on the chunk. Whether something is visible is a
 * fact about a camera, not about the terrain, and a world with nothing drawing it
 * has no answer to give &mdash; so the answer lives with the side of the engine that
 * asked the question.
 *
 * <h2>Two threads, two different needs</h2>
 *
 * <p>{@code hidden} is written by the render thread and read by the mesh workers, so
 * it is volatile. The streak is only ever advanced by the render thread, from the
 * occlusion readback, and needs no synchronisation at all.
 *
 * <p>Entries are per chunk and outlive nothing on their own: a table keyed by
 * position does not notice a chunk unloading, and the entries most likely to be
 * stranded are exactly the hidden ones, which are no longer in the resident mesh set
 * the renderer walks. {@link #forgetIf} is what keeps that from accumulating, and
 * the renderer calls it from the same pass that drops orphaned meshes.
 */
public final class ChunkOcclusionState {

    /**
     * Per-chunk occlusion, allocated once on first use rather than per query, so the
     * render thread's frame loop and the mesh workers' lookups both stay
     * allocation-free.
     */
    private static final class Entry {

        /** Read by mesh workers, written by the render thread. */
        private volatile boolean hidden;

        /** Render thread only. */
        private int streak;
    }

    private final Map<Long, Entry> entries = new ConcurrentHashMap<>();

    // ===============================================================
    // Meshing (any thread)
    // ===============================================================

    /**
     * @param key the packed chunk position.
     * @return {@code true} if this chunk's mesh was evicted for sustained occlusion
     *         and should not be rebuilt yet.
     */
    public boolean isHidden(long key) {
        Entry entry = entries.get(key);
        return entry != null && entry.hidden;
    }

    // ===============================================================
    // Occlusion readback (render thread)
    // ===============================================================

    /**
     * Records a confirmed-visible result, clearing the hidden streak.
     *
     * @param key the packed chunk position.
     */
    public void recordVisible(long key) {
        Entry entry = entries.get(key);
        if (entry != null) {
            entry.streak = 0;
        }
    }

    /**
     * Records a confirmed-hidden result.
     *
     * @param key the packed chunk position.
     * @return the new consecutive-hidden-frame count.
     */
    public int recordHidden(long key) {
        return ++entryFor(key).streak;
    }

    /**
     * Marks a chunk's mesh evicted after a sustained hidden streak, which is what
     * makes the mesher skip it.
     *
     * @param key the packed chunk position.
     */
    public void markEvicted(long key) {
        Entry entry = entryFor(key);
        entry.streak = 0;
        entry.hidden = true;
    }

    /**
     * Clears the evicted marker, for a chunk that has become a render candidate
     * again.
     *
     * @param key the packed chunk position.
     */
    public void clearEvicted(long key) {
        Entry entry = entries.get(key);
        if (entry != null) {
            entry.streak = 0;
            entry.hidden = false;
        }
    }

    /**
     * Drops the entries for chunks a predicate rejects, for use when chunks unload.
     *
     * @param unloaded tested against each packed chunk position; entries it accepts
     *                 are removed.
     */
    public void forgetIf(LongPredicate unloaded) {
        Iterator<Map.Entry<Long, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            if (unloaded.test(it.next().getKey())) {
                it.remove();
            }
        }
    }

    /** @return how many chunks currently have occlusion state tracked. */
    public int trackedChunks() {
        return entries.size();
    }

    private Entry entryFor(long key) {
        return entries.computeIfAbsent(key, ignored -> new Entry());
    }
}
