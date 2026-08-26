package engine.strata.common.world.chunk;

// ===============================================================
// ChunkStorage
// ===============================================================

/**
 * What the chunk system needs from persistence, and nothing more.
 *
 * <p>Declared here rather than in {@code world.storage} so the dependency runs one
 * way: the storage layer knows about chunks, chunks know only this interface. That
 * keeps the region format, the codecs and the save thread entirely out of the
 * chunk system's compile surface, and lets tests drive the chunk system with a
 * stub or with no storage at all.
 *
 * <p>Implementations are reached from the generation thread ({@link #load}) and the
 * streaming thread ({@link #save}) and must be safe for both.
 */
public interface ChunkStorage {

    /**
     * Reads a chunk's stored contents, if it was ever saved.
     *
     * <p>Called before generation, and its result decides whether generation runs at
     * all: a chunk a player edited must come back as they left it rather than being
     * regenerated from the seed.
     *
     * <p>Takes a coordinate and returns a snapshot rather than filling a {@link Chunk}
     * the caller supplies, so a miss costs nothing. Most of an unbounded vertical
     * world is sky that was never saved and is proven air without sampling, and
     * allocating a chunk object per position just to discover there is nothing on
     * disk would undo that optimisation on the busiest path in streaming.
     *
     * @return the stored contents, already translated into the live id space, or
     *         {@code null} if this chunk was never saved.
     */
    ChunkSnapshot load(int chunkX, int chunkY, int chunkZ);

    /**
     * Hands a captured chunk to storage.
     *
     * <p>Must return promptly &mdash; it is called from the streaming pass, and the
     * compression and file I/O belong on the implementation's own thread. The
     * snapshot is immutable, so nothing the caller does afterwards can disturb it.
     *
     * @param snapshot the captured contents.
     */
    void save(ChunkSnapshot snapshot);
}
