package engine.strata.common.world.storage;

import engine.strata.common.world.chunk.Region;

// ===============================================================
// RegionPos
// ===============================================================

/**
 * The coordinate of one region file: a {@code 16 x 16 x 16} block of chunks.
 *
 * <p>Three-dimensional, unlike the flat scheme a surface-bounded world can get
 * away with. This world is unbounded vertically, so a two-axis region would have to
 * hold an unbounded column of chunks in one file and its index could not be a fixed
 * table. Cubing the region instead keeps every file a fixed 4096 entries and lets
 * altitude be paged exactly like horizontal distance.
 *
 * <p>Reuses {@link Region#SIZE}, which the in-memory culling regions already use,
 * so the on-disk grouping and the render-side grouping share one granularity.
 *
 * @param x region X.
 * @param y region Y.
 * @param z region Z.
 */
record RegionPos(int x, int y, int z) {

    /** Chunks per region axis. */
    static final int CHUNKS_PER_AXIS = Region.SIZE;

    /** Chunks per region: {@code 16³}. */
    static final int CHUNK_COUNT = CHUNKS_PER_AXIS * CHUNKS_PER_AXIS * CHUNKS_PER_AXIS;

    /**
     * Resolves the region containing a chunk.
     *
     * @return the owning region coordinate.
     */
    static RegionPos containing(int chunkX, int chunkY, int chunkZ) {
        return new RegionPos(
                Math.floorDiv(chunkX, CHUNKS_PER_AXIS),
                Math.floorDiv(chunkY, CHUNKS_PER_AXIS),
                Math.floorDiv(chunkZ, CHUNKS_PER_AXIS));
    }

    /**
     * Indexes a chunk within its region's entry table.
     *
     * <p>Uses {@link Math#floorMod} rather than a mask so negative coordinates land
     * correctly: at the origin, chunk {@code -1} belongs to region {@code -1} at
     * local index {@code 15}, which a two's-complement mask would also give but only
     * by accident of the size being a power of two. Stating it as a floor
     * modulus keeps it correct if the region size ever changes.
     *
     * @return the entry index, {@code 0} to {@link #CHUNK_COUNT} exclusive.
     */
    static int chunkIndex(int chunkX, int chunkY, int chunkZ) {
        int localX = Math.floorMod(chunkX, CHUNKS_PER_AXIS);
        int localY = Math.floorMod(chunkY, CHUNKS_PER_AXIS);
        int localZ = Math.floorMod(chunkZ, CHUNKS_PER_AXIS);
        return (localY * CHUNKS_PER_AXIS + localZ) * CHUNKS_PER_AXIS + localX;
    }

    /** @return the file name this region is stored under. */
    String fileName() {
        return "r." + x + "." + y + "." + z + ".strregion";
    }

    @Override
    public String toString() {
        return "RegionPos[" + x + ", " + y + ", " + z + "]";
    }
}
