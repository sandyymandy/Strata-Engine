package engine.strata.common.world.chunk;

// ===============================================================
// ChunkPos
// ===============================================================

/**
 * An immutable chunk coordinate triplet used as a map key and work-queue item
 * across the generation, meshing, and rendering systems.
 *
 * <p>Following the true-3D chunk refactor a chunk is a standalone
 * {@code 32×32×32} volume addressed on all three axes, so the position carries
 * an explicit {@code y} alongside {@code x} and {@code z}. Implemented as a
 * record so equality and hashing come for free and remain consistent everywhere
 * the position is used as a key.
 *
 * @param x the chunk X coordinate.
 * @param y the chunk Y coordinate.
 * @param z the chunk Z coordinate.
 */
public record ChunkPos(int x, int y, int z) {

    /**
     * world-space cord
     */
    public static int worldToChunk(double worldCoordinate) {
        return blockToChunk((int) Math.floor(worldCoordinate));
    }

    /** Returns the chunk containing an integer block coordinate. */
    public static int blockToChunk(int blockCoordinate) {
        return Math.floorDiv(blockCoordinate, Chunk.SIZE);
    }

    /**
     * block's cordinate in chunk-space
     */
    public static int blockToLocal(int blockCoordinate) {
        return Math.floorMod(blockCoordinate, Chunk.SIZE);
    }

    /** chunk's offset to block in world-space? Is this useful?*/
    public static int chunkToBlock(int chunkCoordinate) {
        return chunkCoordinate * Chunk.SIZE;
    }

    // ===============================================================
    // Packed Keys
    // ===============================================================

    /**
     * Packs a chunk position into a single {@code long}.
     *
     * <p>For maps walked every frame, where a {@link ChunkPos} key would cost an
     * allocation and an object hash per chunk. Twenty-one bits per axis covers
     * &plusmn;1,048,575 chunks, which is &plusmn;33 million blocks &mdash; far
     * beyond any distance the streaming volume reaches.
     *
     * @param chunkX the chunk X coordinate.
     * @param chunkY the chunk Y coordinate.
     * @param chunkZ the chunk Z coordinate.
     * @return the packed key.
     */
    public static long pack(int chunkX, int chunkY, int chunkZ) {
        return ((chunkX & 0x1FFFFFL) << 42)
                | ((chunkY & 0x1FFFFFL) << 21)
                | (chunkZ & 0x1FFFFFL);
    }

    /** @return this position packed by {@link #pack(int, int, int)}. */
    public long packed() {
        return pack(x, y, z);
    }

    /** @return the chunk X coordinate held in a packed key. */
    public static int unpackX(long key) {
        return signExtend21((int) ((key >> 42) & 0x1FFFFFL));
    }

    /** @return the chunk Y coordinate held in a packed key. */
    public static int unpackY(long key) {
        return signExtend21((int) ((key >> 21) & 0x1FFFFFL));
    }

    /** @return the chunk Z coordinate held in a packed key. */
    public static int unpackZ(long key) {
        return signExtend21((int) (key & 0x1FFFFFL));
    }

    /**
     * Restores the sign of a 21-bit field, so negative chunk coordinates survive
     * the round trip.
     */
    private static int signExtend21(int value) {
        return (value & 0x100000) != 0 ? (value | ~0x1FFFFF) : value;
    }

    @Override
    public String toString() {
        return String.format("ChunkPos[%d, %d, %d]", x, y, z);
    }
}