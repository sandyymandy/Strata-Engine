package engine.strata.common.world.chunk;

import engine.strata.api.data.DataContainer;

// ===============================================================
// ChunkSnapshot
// ===============================================================

/**
 * An immutable copy of one chunk's voxel storage, taken at a single instant.
 *
 * <p>This is what crosses the boundary between the world and the save thread, and
 * the reason it exists is an ordering hazard rather than tidiness. A chunk is
 * unloaded on the streaming thread, but {@code ChunkManager.getOrCreateChunk} can
 * recreate that same coordinate on the generator thread immediately afterwards. If
 * the save thread held the {@link Chunk} itself and read it later, it could
 * serialise a coordinate that had already been replaced, or read storage midway
 * through a fresh generation pass.
 *
 * <p>Capturing instead copies the palette and packed indices while the chunk
 * manager's monitor is held &mdash; at most a 32 KiB array copy, microseconds
 * &mdash; and hands the save thread something nothing can mutate underneath it.
 * Compression and file I/O then happen entirely off the tick, and because captures
 * are enqueued in the order they were taken and drained by a single writer, a
 * recreated chunk's later capture always lands after the earlier one.
 *
 * <p>A uniform chunk carries only its state id: the region file stores it in the
 * header entry and writes no payload bytes at all. Since most of an unbounded
 * vertical world is air, that case is the dominant one.
 */
public final class ChunkSnapshot {

    private final int chunkX;
    private final int chunkY;
    private final int chunkZ;

    private final boolean uniform;
    private final int uniformStateId;

    private final int[] palette;
    private final int bitsPerEntry;
    private final long[] indices;

    /**
     * Addon data attached to the chunk, already copied, or {@code null} if it had none.
     *
     * <p>Carried alongside the voxels rather than saved separately because it belongs
     * to the same chunk and must reach disk in the same write. Splitting them would
     * let a crash land one without the other.
     */
    private DataContainer persistentData;

    /** The encoded per-block data channels, already copied, or {@code null} if empty. */
    private DataContainer blockData;

    private ChunkSnapshot(int chunkX, int chunkY, int chunkZ, boolean uniform, int uniformStateId,
                          int[] palette, int bitsPerEntry, long[] indices) {
        this.chunkX = chunkX;
        this.chunkY = chunkY;
        this.chunkZ = chunkZ;
        this.uniform = uniform;
        this.uniformStateId = uniformStateId;
        this.palette = palette;
        this.bitsPerEntry = bitsPerEntry;
        this.indices = indices;
    }

    /**
     * Attaches the chunk's non-voxel contents. Called only while the snapshot is
     * being built, before it is published to the save queue.
     *
     * @param persistentData addon data, or {@code null}.
     * @param blockData      encoded channels, or {@code null}.
     * @return this snapshot.
     */
    ChunkSnapshot withExtras(DataContainer persistentData, DataContainer blockData) {
        this.persistentData = persistentData;
        this.blockData = blockData;
        return this;
    }

    /** @return the chunk's addon data, or {@code null} if it had none. */
    public DataContainer persistentData() {
        return persistentData;
    }

    /** @return the encoded per-block channels, or {@code null} if there were none. */
    public DataContainer blockData() {
        return blockData;
    }

    /**
     * Attaches decoded contents on the load path.
     *
     * @param persistentData addon data, or {@code null}.
     * @param blockData      encoded channels, or {@code null}.
     * @return this snapshot.
     */
    public ChunkSnapshot withDecodedExtras(DataContainer persistentData, DataContainer blockData) {
        return withExtras(persistentData, blockData);
    }

    /** @return {@code true} if anything beyond the voxels needs storing. */
    public boolean hasExtras() {
        return persistentData != null || blockData != null;
    }

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Captures a chunk whose every voxel holds one state.
     *
     * @param stateId the global state id every voxel holds.
     * @return the snapshot.
     */
    static ChunkSnapshot uniform(int chunkX, int chunkY, int chunkZ, int stateId) {
        return new ChunkSnapshot(chunkX, chunkY, chunkZ, true, stateId, null, 0, null);
    }

    /**
     * Captures a chunk holding more than one state.
     *
     * @param palette      the distinct global state ids present, in index order.
     * @param bitsPerEntry the packed index width.
     * @param indices      the packed palette indices.
     * @return the snapshot.
     */
    static ChunkSnapshot paletted(int chunkX, int chunkY, int chunkZ,
                                  int[] palette, int bitsPerEntry, long[] indices) {
        return new ChunkSnapshot(chunkX, chunkY, chunkZ, false, 0, palette, bitsPerEntry, indices);
    }

    /**
     * Rebuilds a snapshot from decoded storage, for the load direction.
     *
     * @param palette      the palette, in index order.
     * @param bitsPerEntry the packed index width.
     * @param indices      the packed palette indices.
     * @return the snapshot.
     */
    public static ChunkSnapshot ofPalette(int chunkX, int chunkY, int chunkZ,
                                          int[] palette, int bitsPerEntry, long[] indices) {
        return paletted(chunkX, chunkY, chunkZ, palette, bitsPerEntry, indices);
    }

    /**
     * Rebuilds a uniform snapshot, for the load direction.
     *
     * @param stateId the global state id every voxel holds.
     * @return the snapshot.
     */
    public static ChunkSnapshot ofUniform(int chunkX, int chunkY, int chunkZ, int stateId) {
        return uniform(chunkX, chunkY, chunkZ, stateId);
    }

    // ===============================================================
    // Access
    // ===============================================================

    public int chunkX() {
        return chunkX;
    }

    public int chunkY() {
        return chunkY;
    }

    public int chunkZ() {
        return chunkZ;
    }

    /** @return {@code true} if every voxel holds one state, so no payload is needed. */
    public boolean isUniform() {
        return uniform;
    }

    /**
     * @return the state id every voxel holds.
     * @throws IllegalStateException if the snapshot is not uniform.
     */
    public int uniformStateId() {
        if (!uniform) {
            throw new IllegalStateException(
                    "Chunk [" + chunkX + ", " + chunkY + ", " + chunkZ
                    + "] is not uniform; it holds " + palette.length + " distinct states");
        }
        return uniformStateId;
    }

    /**
     * @return the palette, in index order. Returned by reference: the snapshot is
     *         immutable by contract and its consumers are the codec and the remap
     *         pass, both of which only read.
     * @throws IllegalStateException if the snapshot is uniform.
     */
    public int[] palette() {
        requirePaletted();
        return palette;
    }

    /**
     * @return the packed index width.
     * @throws IllegalStateException if the snapshot is uniform.
     */
    public int bitsPerEntry() {
        requirePaletted();
        return bitsPerEntry;
    }

    /**
     * @return the packed palette indices.
     * @throws IllegalStateException if the snapshot is uniform.
     */
    public long[] indices() {
        requirePaletted();
        return indices;
    }

    private void requirePaletted() {
        if (uniform) {
            throw new IllegalStateException(
                    "Chunk [" + chunkX + ", " + chunkY + ", " + chunkZ
                    + "] is uniform; its single state id is in uniformStateId(), not a palette");
        }
    }

    @Override
    public String toString() {
        if (uniform) {
            return "ChunkSnapshot[" + chunkX + ", " + chunkY + ", " + chunkZ
                    + "] uniform state " + uniformStateId;
        }
        return "ChunkSnapshot[" + chunkX + ", " + chunkY + ", " + chunkZ + "] "
                + palette.length + " states at " + bitsPerEntry + " bits";
    }
}
