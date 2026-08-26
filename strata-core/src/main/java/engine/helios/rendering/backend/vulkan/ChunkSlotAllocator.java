package engine.helios.rendering.backend.vulkan;

import java.util.ArrayDeque;

// ===============================================================
// ChunkSlotAllocator
// ===============================================================

/**
 * Hands out stable dense integer slot ids for resident arena chunk meshes and
 * reclaims them on disposal.
 *
 * <p>The GPU occlusion path keeps a persistent per-chunk visibility flag that
 * must survive across frames even though the per-frame draw metadata is rebuilt
 * in a different order every frame. Keying that flag by the chunk's arena mesh
 * would need a map lookup on the GPU; instead every resident mesh is assigned a
 * small, stable index into a flat visibility buffer. Ids are dense (freed ids are
 * reused first) so the visibility buffer stays tightly packed and can be sized to
 * the peak resident set rather than the whole world.
 *
 * <p>Allocation prefers the lowest previously-freed id, falling back to a fresh
 * high-water id, so the maximum live id tracks the concurrent resident count.
 * Pure CPU logic owning no GPU handles; render-thread only, not synchronized.
 */
final class ChunkSlotAllocator {

    /** Returned by {@link #alloc()} when the fixed slot capacity is exhausted. */
    static final int NO_SLOT = -1;

    private final int capacity;

    /** Freed ids available for immediate reuse, lowest reused first. */
    private final ArrayDeque<Integer> freed = new ArrayDeque<>();

    /** Next never-yet-allocated id; the high-water mark. */
    private int next = 0;

    /** Count of currently live ids, for capacity-pressure diagnostics. */
    private int live = 0;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * @param capacity the number of distinct slot ids this allocator may hand out
     *                 at once; must match the size of the GPU visibility buffer.
     */
    ChunkSlotAllocator(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Slot capacity must be positive");
        }
        this.capacity = capacity;
    }

    // ===============================================================
    // Allocation
    // ===============================================================

    /**
     * Allocates a slot id, reusing a freed id when one is available.
     *
     * @return a slot id in {@code [0, capacity)}, or {@link #NO_SLOT} if full.
     */
    int alloc() {
        Integer reused = freed.pollFirst();
        if (reused != null) {
            live++;
            return reused;
        }
        if (next >= capacity) {
            return NO_SLOT;
        }
        live++;
        return next++;
    }

    /**
     * Returns a slot id to the free pool for reuse.
     *
     * @param slot a slot id previously returned by {@link #alloc()}.
     */
    void free(int slot) {
        if (slot < 0 || slot >= capacity) {
            throw new IllegalArgumentException("Freeing an out-of-range slot: " + slot);
        }
        freed.addLast(slot);
        live--;
    }

    // ===============================================================
    // Metrics
    // ===============================================================

    int capacity() {
        return capacity;
    }

    /** @return the number of currently live slot ids. */
    int live() {
        return live;
    }

    /** @return the exclusive upper bound of ids ever handed out, for buffer-range hints. */
    int highWater() {
        return next;
    }
}
