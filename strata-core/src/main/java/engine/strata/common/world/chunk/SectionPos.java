package engine.strata.common.world.chunk;

// ===============================================================
// SectionPos
// ===============================================================

/**
 * A level-aware voxel section coordinate: the LOD-octree analogue of a
 * {@link ChunkPos}, extended with an explicit detail {@code level} so a single
 * value addresses both a position and a resolution.
 *
 * <p>Levels form a power-of-two pyramid. Level {@code 0} is full detail: a
 * section covers {@code 32} blocks per axis and each of its {@code 32³} voxels
 * is one block &mdash; identical to a {@link Chunk}. Each higher level covers
 * twice the extent for the same {@code 32³} voxel grid, so a level-{@code L}
 * section spans {@code 32 · 2^L} blocks per axis and each voxel represents a
 * {@code 2^L}-cubed block group. The coarsest level is {@link #MAX_LEVEL}.
 *
 * <p>It lives beside {@link ChunkPos} rather than with the code that draws
 * coarse terrain because it is a coordinate and nothing more, and because a
 * section is now something the two sides of a connection talk about: a client
 * asks for one by level and position, and the server generates it without ever
 * knowing what it will be drawn as.
 *
 * <p>The octree relationship is the spine of both LOD selection and the GPU
 * traversal. A parent at level {@code L+1} has up to eight children at level
 * {@code L}; the child index {@code 0–7} is the low bit of each of the child's
 * {@code x, y, z}, so {@code parent = (x>>1, y>>1, z>>1)} and
 * {@code childIndex = (x&1) | ((y&1)<<1) | ((z&1)<<2)}. Level {@code 0} sections
 * coincide exactly with chunk coordinates (see {@link #ofChunk(int, int, int)}),
 * which is why a level-0 section never travels: at that resolution the client is
 * sent the chunk itself.
 *
 * <p>The identity packs into a single {@code long} for use as a lock-free map key
 * and as the id the GPU node buffer references: {@code 3} bits of level and
 * {@code 20} signed bits per axis. A 20-bit axis spans {@code ±524 288} sections,
 * which at level 0 is {@code ±16.7M} blocks &mdash; far beyond any reachable
 * render distance.
 *
 * @param level the detail level in {@code [0, MAX_LEVEL]}.
 * @param x     the section X in this level's grid.
 * @param y     the section Y in this level's grid.
 * @param z     the section Z in this level's grid.
 */
public record SectionPos(int level, int x, int y, int z) {

    /** Edge length in voxels of every section, at any level (the {@code 32³} grid). */
    public static final int SIZE = 32;

    /** The coarsest detail level; the roots the GPU traversal descends from. */
    public static final int MAX_LEVEL = 4;

    // Bit budget of the packed long: 3-bit level + 20-bit signed x/y/z.
    private static final int AXIS_BITS = 20;
    private static final long AXIS_MASK = (1L << AXIS_BITS) - 1;
    private static final int LEVEL_SHIFT = AXIS_BITS * 3;      // 60
    private static final int X_SHIFT = AXIS_BITS * 2;          // 40
    private static final int Y_SHIFT = AXIS_BITS;              // 20
    private static final long LEVEL_MASK = 0x7L;               // 3 bits
    private static final int AXIS_SIGN_BIT = 1 << (AXIS_BITS - 1);

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * @throws IllegalArgumentException if {@code level} is outside
     *                                  {@code [0, MAX_LEVEL]}.
     */
    public SectionPos {
        if (level < 0 || level > MAX_LEVEL) {
            throw new IllegalArgumentException(
                    "Section level out of range [0, " + MAX_LEVEL + "]: " + level);
        }
    }

    /**
     * Returns the full-detail (level 0) section coinciding with a chunk
     * coordinate, since a level-0 section and a chunk are the same {@code 32³}
     * cube at the same position.
     *
     * @return the level-0 section at that position.
     */
    public static SectionPos ofChunk(int chunkX, int chunkY, int chunkZ) {
        return new SectionPos(0, chunkX, chunkY, chunkZ);
    }

    // ===============================================================
    // Packing
    // ===============================================================

    /**
     * Packs a level and position into the {@code long} section id used as a map
     * key and referenced by the GPU node buffer.
     *
     * @param level the detail level.
     * @param x     section X.
     * @param y     section Y.
     * @param z     section Z.
     * @return the packed id.
     */
    public static long pack(int level, int x, int y, int z) {
        return ((long) (level & LEVEL_MASK) << LEVEL_SHIFT)
                | ((x & AXIS_MASK) << X_SHIFT)
                | ((y & AXIS_MASK) << Y_SHIFT)
                | (z & AXIS_MASK);
    }

    /** @return this section's packed {@code long} id. */
    public long toLong() {
        return pack(level, x, y, z);
    }

    /**
     * Reconstructs a section from its packed id.
     *
     * @param packed a value produced by {@link #pack(int, int, int, int)}.
     * @return the unpacked section.
     */
    public static SectionPos fromLong(long packed) {
        int level = (int) ((packed >>> LEVEL_SHIFT) & LEVEL_MASK);
        int x = signExtend((int) ((packed >>> X_SHIFT) & AXIS_MASK));
        int y = signExtend((int) ((packed >>> Y_SHIFT) & AXIS_MASK));
        int z = signExtend((int) (packed & AXIS_MASK));
        return new SectionPos(level, x, y, z);
    }

    /** Sign-extends a 20-bit two's-complement axis field back to a full {@code int}. */
    private static int signExtend(int value) {
        return (value & AXIS_SIGN_BIT) != 0 ? (value | ~(int) AXIS_MASK) : value;
    }

    // ===============================================================
    // Octree Navigation
    // ===============================================================

    /**
     * Returns the parent section one level coarser that contains this one.
     *
     * @return the parent section.
     * @throws IllegalStateException if this section is already at
     *                               {@link #MAX_LEVEL}.
     */
    public SectionPos parent() {
        if (level >= MAX_LEVEL) {
            throw new IllegalStateException("Top-level section has no parent: " + this);
        }
        return new SectionPos(level + 1, x >> 1, y >> 1, z >> 1);
    }

    /**
     * Returns this section's index {@code 0–7} within its parent, i.e. which of
     * the parent's eight child slots it occupies. Undefined for a top-level
     * section, which has no parent.
     *
     * @return the child index, {@code (x&1) | ((y&1)<<1) | ((z&1)<<2)}.
     */
    public int childIndex() {
        return (x & 1) | ((y & 1) << 1) | ((z & 1) << 2);
    }

    /**
     * Returns the child section one level finer at the given child index.
     *
     * @param index the child slot {@code 0–7}, low bit X, then Y, then Z.
     * @return the child section.
     * @throws IllegalStateException    if this section is already at level 0.
     * @throws IllegalArgumentException if {@code index} is outside {@code [0, 7]}.
     */
    public SectionPos child(int index) {
        if (level <= 0) {
            throw new IllegalStateException("Level-0 section has no children: " + this);
        }
        if (index < 0 || index > 7) {
            throw new IllegalArgumentException("Child index out of range [0, 7]: " + index);
        }
        return new SectionPos(level - 1,
                (x << 1) | (index & 1),
                (y << 1) | ((index >> 1) & 1),
                (z << 1) | ((index >> 2) & 1));
    }

    // ===============================================================
    // World-Space Extent
    // ===============================================================

    /** @return the edge length in blocks this section spans: {@code 32 · 2^level}. */
    public int spanBlocks() {
        return SIZE << level;
    }

    /** @return the world-space block size a single voxel of this section represents ({@code 2^level}). */
    public int voxelBlocks() {
        return 1 << level;
    }

    /** @return the world-space X of this section's minimum corner, in blocks. */
    public int originBlockX() {
        return x * spanBlocks();
    }

    /** @return the world-space Y of this section's minimum corner, in blocks. */
    public int originBlockY() {
        return y * spanBlocks();
    }

    /** @return the world-space Z of this section's minimum corner, in blocks. */
    public int originBlockZ() {
        return z * spanBlocks();
    }

    @Override
    public String toString() {
        return String.format("SectionPos[L%d, %d, %d, %d]", level, x, y, z);
    }
}
