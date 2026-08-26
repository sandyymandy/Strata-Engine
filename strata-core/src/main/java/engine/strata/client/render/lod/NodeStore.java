package engine.strata.client.render.lod;

import engine.strata.common.world.chunk.SectionPos;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.BitSet;
import java.util.function.IntConsumer;

// ===============================================================
// NodeStore
// ===============================================================

/**
 * Flat storage for the sparse LOD octree's nodes, mirrored into a packed byte
 * buffer the GPU traversal reads directly.
 *
 * <p>Each node is addressed by a dense integer id and carries the fields the GPU
 * walk needs: the {@link SectionPos} it represents (packed, so the shader can
 * derive the world AABB from level + position), the geometry id of its built
 * mesh (or {@link #NO_GEOMETRY}), and its children as a <em>compacted</em> run &mdash;
 * a base node id plus an eight-bit existence mask. The children of a node occupy a
 * contiguous span of node ids {@code [childPointer, childPointer + childCount)},
 * and child slot {@code s} (when the mask says it exists) lives at
 * {@code childPointer + popcount(mask & ((1<<s)-1))}. A slot the mask reports empty
 * is guaranteed absent, so neither the CPU tree nor the GPU walk ever stores or
 * visits it &mdash; the key sparse-octree optimisation from the design.
 *
 * <p>A node's <em>existence mask</em> (which of the eight children are non-empty)
 * is distinct from whether those children are currently <em>expanded</em> into a
 * materialized run: a leaf carries an existence mask &mdash; set when its geometry
 * is attached &mdash; long before it is ever expanded, and the GPU traversal reads
 * that mask to decide whether to emit a build request for a child it does not have
 * yet. Expansion is recorded separately by a valid {@code childPointer}; the packed
 * record flags it so {@code childPointer == 0} is never mistaken for "expanded at
 * node 0".
 *
 * <p>The GPU record is exactly {@link #GPU_STRIDE} bytes:
 * <pre>
 *   +0  uint  sectionId low 32
 *   +4  uint  sectionId high 32
 *   +8  int   geometryId (-1 = none)
 *   +12 uint  (childPointer &amp; 0x7FFFFF) | (expanded &lt;&lt; 23) | (existenceMask &lt;&lt; 24)
 * </pre>
 * Whenever a node's fields change the owner calls {@link #invalidate(int)} (the
 * field setters here do so automatically), which repacks that node's 16 bytes and
 * marks it dirty; {@link #forEachDirty(IntConsumer)} then lets the uploader stream
 * only the changed records, keeping the CPU and GPU trees eventually consistent
 * through a small per-frame dirty-set upload.
 *
 * <p>Node ids come from an internal size-bucketed run allocator: a freed run of
 * {@code K} ids is reused by the next {@code K}-id request, and only a fresh
 * high-water request grows the backing storage. Since a node's direct children
 * number one to eight, runs are always small and the bucket set is tiny. Pure CPU
 * state owning no GPU handles; single-threaded (the node-manager thread), not
 * synchronized.
 */
public final class NodeStore {

    /** Sentinel node id meaning "no node" (unset parent, absent child, empty run). */
    public static final int NO_NODE = -1;

    /** Sentinel geometry id meaning a node currently carries no built mesh. */
    public static final int NO_GEOMETRY = -1;

    /** Bytes of one node's GPU-mirror record. */
    public static final int GPU_STRIDE = 16;

    /** Largest contiguous run the allocator buckets: a node has at most eight children. */
    private static final int MAX_RUN = 8;

    /** {@code childPointer} occupies the low 23 bits of the packed word. */
    private static final int POINTER_MASK = 0x007F_FFFF;

    /** Bit 23 of the packed word flags a node whose children are materialized. */
    private static final int EXPANDED_BIT = 1 << 23;

    // ── Per-node fields, indexed by node id ─────────────────────────────────────
    private long[] sectionId;
    private int[] geometryId;
    private int[] childPointer;
    private int[] existenceMask;
    private int[] parent;
    private boolean[] live;

    /** Packed 16-byte-per-node GPU mirror, always current for every live node. */
    private ByteBuffer gpuMirror;

    /** Node ids whose GPU record changed since the last {@link #clearDirty()}. */
    private final BitSet dirty = new BitSet();

    private final RunAllocator allocator = new RunAllocator();

    private int capacity;
    private int liveCount;

    // ===============================================================
    // Construction
    // ===============================================================

    /** Creates a store pre-sized for {@code initialCapacity} nodes; it grows as needed. */
    public NodeStore(int initialCapacity) {
        if (initialCapacity <= 0) {
            throw new IllegalArgumentException("Initial capacity must be positive: " + initialCapacity);
        }
        this.capacity = initialCapacity;
        this.sectionId = new long[capacity];
        this.geometryId = new int[capacity];
        this.childPointer = new int[capacity];
        this.existenceMask = new int[capacity];
        this.parent = new int[capacity];
        this.live = new boolean[capacity];
        this.gpuMirror = allocateMirror(capacity);
    }

    // ===============================================================
    // Allocation
    // ===============================================================

    /**
     * Allocates a single node, returning its id with default fields (no section,
     * no geometry, no children, no parent). Equivalent to {@code allocateRun(1)}.
     *
     * @return the new node id.
     */
    public int allocate() {
        return allocateRun(1);
    }

    /**
     * Allocates a contiguous run of {@code count} node ids &mdash; the storage for
     * one node's compacted children &mdash; and returns the run's base id. Every id
     * in {@code [base, base + count)} becomes live with default fields.
     *
     * @param count the run length, {@code 1..8}.
     * @return the base node id of the run.
     */
    public int allocateRun(int count) {
        if (count < 1 || count > MAX_RUN) {
            throw new IllegalArgumentException("Run length out of range [1, " + MAX_RUN + "]: " + count);
        }
        int base = allocator.alloc(count);
        ensureCapacity(allocator.highWater());
        for (int i = 0; i < count; i++) {
            initNode(base + i);
        }
        liveCount += count;
        return base;
    }

    /**
     * Frees a run of node ids previously returned by {@link #allocateRun(int)},
     * returning them to the allocator for reuse and dropping any pending dirty
     * records for them.
     *
     * @param base  the run's base id.
     * @param count the run length.
     */
    public void freeRun(int base, int count) {
        if (count < 1 || count > MAX_RUN) {
            throw new IllegalArgumentException("Run length out of range [1, " + MAX_RUN + "]: " + count);
        }
        for (int i = 0; i < count; i++) {
            int id = base + i;
            checkLive(id);
            live[id] = false;
            dirty.clear(id);
        }
        allocator.free(base, count);
        liveCount -= count;
    }

    private void initNode(int id) {
        live[id] = true;
        sectionId[id] = 0L;
        geometryId[id] = NO_GEOMETRY;
        childPointer[id] = NO_NODE;
        existenceMask[id] = 0;
        parent[id] = NO_NODE;
        pack(id);
        dirty.set(id);
    }

    // ===============================================================
    // Field Access
    // ===============================================================

    public void setSection(int id, SectionPos pos) {
        checkLive(id);
        sectionId[id] = pos.toLong();
        invalidate(id);
    }

    public SectionPos section(int id) {
        checkLive(id);
        return SectionPos.fromLong(sectionId[id]);
    }

    public void setGeometry(int id, int geometry) {
        checkLive(id);
        geometryId[id] = geometry;
        invalidate(id);
    }

    public int geometry(int id) {
        checkLive(id);
        return geometryId[id];
    }

    /** @return {@code true} if this node currently carries a built mesh. */
    public boolean hasGeometry(int id) {
        checkLive(id);
        return geometryId[id] != NO_GEOMETRY;
    }

    /**
     * Records which of the eight child slots are non-empty. This is the
     * child-existence mask, independent of whether the children are materialized;
     * it is normally set when a node's geometry is attached.
     *
     * @param id   the node.
     * @param mask the eight-bit existence mask (bits above 8 ignored).
     */
    public void setExistenceMask(int id, int mask) {
        checkLive(id);
        existenceMask[id] = mask & 0xFF;
        invalidate(id);
    }

    /**
     * Marks a node expanded, pointing it at the compacted run holding its existing
     * children. The run must hold exactly {@link #childCount(int)} nodes.
     *
     * @param id   the node.
     * @param base the child run's base id.
     */
    public void expand(int id, int base) {
        checkLive(id);
        childPointer[id] = base;
        invalidate(id);
    }

    /** Marks a node no longer expanded (its children run has been freed elsewhere). */
    public void collapse(int id) {
        checkLive(id);
        childPointer[id] = NO_NODE;
        invalidate(id);
    }

    /** @return {@code true} if this node's children are currently materialized. */
    public boolean isExpanded(int id) {
        checkLive(id);
        return childPointer[id] != NO_NODE;
    }

    /** @return the base node id of this node's child run; undefined unless {@link #isExpanded(int)}. */
    public int expansionBase(int id) {
        checkLive(id);
        return childPointer[id];
    }

    public void setParent(int id, int parentId) {
        checkLive(id);
        parent[id] = parentId;
        // Parent is CPU-only bookkeeping (not in the GPU record), so no repack.
    }

    public int parent(int id) {
        checkLive(id);
        return parent[id];
    }

    public int existenceMask(int id) {
        checkLive(id);
        return existenceMask[id];
    }

    /** @return the number of existing (non-empty) children ({@code popcount} of the existence mask). */
    public int childCount(int id) {
        checkLive(id);
        return Integer.bitCount(existenceMask[id]);
    }

    /**
     * Resolves a child slot to its node id through the compacted run.
     *
     * @param id   the parent node.
     * @param slot the child slot {@code 0..7}.
     * @return the child node id, or {@link #NO_NODE} if the node is not expanded or
     *         the mask reports the slot empty (in which case it is guaranteed absent).
     */
    public int child(int id, int slot) {
        checkLive(id);
        if (childPointer[id] == NO_NODE) {
            return NO_NODE;
        }
        int mask = existenceMask[id];
        if ((mask & (1 << slot)) == 0) {
            return NO_NODE;
        }
        int compact = Integer.bitCount(mask & ((1 << slot) - 1));
        return childPointer[id] + compact;
    }

    public boolean isLive(int id) {
        return id >= 0 && id < capacity && live[id];
    }

    // ===============================================================
    // GPU Mirror & Dirty Tracking
    // ===============================================================

    /**
     * Repacks a node's GPU record and marks it for re-upload. Called by the field
     * setters; expose it for callers that mutate several fields and want a single
     * explicit invalidation point.
     *
     * @param id the node to invalidate.
     */
    public void invalidate(int id) {
        checkLive(id);
        pack(id);
        dirty.set(id);
    }

    private void pack(int id) {
        int base = id * GPU_STRIDE;
        long sid = sectionId[id];
        gpuMirror.putInt(base, (int) sid);
        gpuMirror.putInt(base + 4, (int) (sid >>> 32));
        gpuMirror.putInt(base + 8, geometryId[id]);
        boolean expanded = childPointer[id] != NO_NODE;
        int ptr = expanded ? (childPointer[id] & POINTER_MASK) | EXPANDED_BIT : 0;
        int packed = ptr | ((existenceMask[id] & 0xFF) << 24);
        gpuMirror.putInt(base + 12, packed);
    }

    /** @return the number of nodes whose GPU record changed since the last {@link #clearDirty()}. */
    public int dirtyCount() {
        return dirty.cardinality();
    }

    /**
     * Visits every dirty node id in ascending order without clearing the set, so
     * the uploader can copy each changed 16-byte record from {@link #gpuMirror()}.
     * Call {@link #clearDirty()} once the upload is recorded.
     *
     * @param consumer receives each dirty node id.
     */
    public void forEachDirty(IntConsumer consumer) {
        for (int id = dirty.nextSetBit(0); id >= 0; id = dirty.nextSetBit(id + 1)) {
            consumer.accept(id);
        }
    }

    /** Clears the dirty set after a completed upload. */
    public void clearDirty() {
        dirty.clear();
    }

    /**
     * @return the packed GPU mirror buffer. Node {@code id}'s record is the
     *         {@link #GPU_STRIDE} bytes at offset {@code id * GPU_STRIDE}. The
     *         buffer is reallocated on growth, so callers must re-fetch it rather
     *         than caching the reference across allocations.
     */
    public ByteBuffer gpuMirror() {
        return gpuMirror;
    }

    /** @return the number of currently live nodes. */
    public int liveCount() {
        return liveCount;
    }

    /** @return the exclusive upper bound of node ids ever allocated, for buffer-range hints. */
    public int highWater() {
        return allocator.highWater();
    }

    // ===============================================================
    // Growth
    // ===============================================================

    private void ensureCapacity(int required) {
        if (required <= capacity) {
            return;
        }
        int newCapacity = capacity;
        while (newCapacity < required) {
            newCapacity <<= 1;
        }
        sectionId = Arrays.copyOf(sectionId, newCapacity);
        geometryId = Arrays.copyOf(geometryId, newCapacity);
        childPointer = Arrays.copyOf(childPointer, newCapacity);
        existenceMask = Arrays.copyOf(existenceMask, newCapacity);
        parent = Arrays.copyOf(parent, newCapacity);
        live = Arrays.copyOf(live, newCapacity);

        ByteBuffer grown = allocateMirror(newCapacity);
        gpuMirror.clear();
        grown.put(gpuMirror);
        grown.clear();
        gpuMirror = grown;

        capacity = newCapacity;
    }

    private static ByteBuffer allocateMirror(int nodes) {
        return ByteBuffer.allocateDirect(nodes * GPU_STRIDE).order(ByteOrder.nativeOrder());
    }

    private void checkLive(int id) {
        if (id < 0 || id >= capacity || !live[id]) {
            throw new IllegalArgumentException("Node id is not live: " + id);
        }
    }

    // ===============================================================
    // Run Allocator
    // ===============================================================

    /**
     * Hands out contiguous runs of node ids. A freed run of size {@code K} is
     * pushed onto bucket {@code K} and reused by the next size-{@code K} request;
     * otherwise a run is bump-allocated at the high-water mark. Runs are never
     * coalesced across size classes, which is acceptable because child runs are
     * always {@code 1..8} ids and the resulting fragmentation is bounded by the
     * eight buckets.
     */
    private static final class RunAllocator {

        @SuppressWarnings("unchecked")
        private final ArrayDeque<Integer>[] freeBySize = new ArrayDeque[MAX_RUN + 1];
        private int highWater = 0;

        RunAllocator() {
            for (int i = 1; i <= MAX_RUN; i++) {
                freeBySize[i] = new ArrayDeque<>();
            }
        }

        int alloc(int size) {
            Integer reused = freeBySize[size].pollFirst();
            if (reused != null) {
                return reused;
            }
            int base = highWater;
            highWater += size;
            return base;
        }

        void free(int base, int size) {
            freeBySize[size].addLast(base);
        }

        int highWater() {
            return highWater;
        }
    }
}
