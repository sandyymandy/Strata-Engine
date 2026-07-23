package engine.helios.rendering.backend.vulkan;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

// ===============================================================
// GpuAllocator
// ===============================================================

/**
 * A CPU-side sub-allocator over a fixed-capacity linear address space, measured
 * in abstract <em>elements</em> (vertices or indices, not bytes). It hands out
 * and reclaims slots inside one large GPU buffer so the whole chunk world can
 * live in a single vertex buffer and a single index buffer, rather than one pair
 * of buffers per chunk.
 *
 * <p>The strategy is first-fit with immediate coalescing: free regions are kept
 * in an address-ordered map, an allocation takes the front of the first region
 * large enough, and a free merges with any adjacent free regions so the space
 * does not fragment into unusable slivers over time. This mirrors the allocation
 * arena Voxy uses for its geometry buffer, kept deliberately simple for the
 * first cut.
 *
 * <p>This class is pure CPU logic and owns no GPU handles, which makes it
 * directly unit-testable in isolation from the device.
 */
final class GpuAllocator {

    /** Returned by {@link #alloc(long)} when no region is large enough. */
    static final long NO_SPACE = -1L;

    private final long capacity;

    /** Free regions as {@code startAddress -> size}, ordered by address. */
    private final TreeMap<Long, Long> freeByAddr = new TreeMap<>();

    /** Live allocations as {@code startAddress -> size}. */
    private final Map<Long, Long> taken = new HashMap<>();

    private long used;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * @param capacity total number of elements this allocator manages.
     */
    GpuAllocator(long capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Capacity must be positive");
        }
        this.capacity = capacity;
        this.freeByAddr.put(0L, capacity);
    }

    // ===============================================================
    // Allocation
    // ===============================================================

    /**
     * Allocates a contiguous run of {@code size} elements.
     *
     * @param size the number of elements required.
     * @return the start address in elements, or {@link #NO_SPACE} if the arena is
     *         too fragmented or full to satisfy the request.
     */
    long alloc(long size) {
        if (size <= 0) {
            throw new IllegalArgumentException("Allocation size must be positive");
        }
        for (Map.Entry<Long, Long> region : freeByAddr.entrySet()) {
            long addr = region.getKey();
            long free = region.getValue();
            if (free >= size) {
                freeByAddr.remove(addr);
                if (free > size) {
                    freeByAddr.put(addr + size, free - size);
                }
                taken.put(addr, size);
                used += size;
                return addr;
            }
        }
        return NO_SPACE;
    }

    /**
     * Frees the allocation starting at {@code addr}, coalescing it with any
     * immediately adjacent free regions.
     *
     * @param addr the start address returned by a prior {@link #alloc(long)}.
     */
    void free(long addr) {
        Long size = taken.remove(addr);
        if (size == null) {
            throw new IllegalStateException("Freeing an address that is not allocated: " + addr);
        }
        used -= size;

        long start = addr;
        long end = addr + size;

        // Merge with the preceding free region if it ends exactly at this start.
        Map.Entry<Long, Long> prev = freeByAddr.floorEntry(start);
        if (prev != null && prev.getKey() + prev.getValue() == start) {
            start = prev.getKey();
            freeByAddr.remove(prev.getKey());
        }

        // Merge with the following free region if it starts exactly at this end.
        Long nextSize = freeByAddr.get(end);
        if (nextSize != null) {
            freeByAddr.remove(end);
            end = end + nextSize;
        }

        freeByAddr.put(start, end - start);
    }

    // ===============================================================
    // Metrics
    // ===============================================================

    long capacity() {
        return capacity;
    }

    long used() {
        return used;
    }

    /** @return used fraction in {@code [0,1]}, for capacity-pressure logging. */
    float usage() {
        return (float) ((double) used / capacity);
    }
}
