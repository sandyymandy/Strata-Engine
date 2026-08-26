package engine.strata.common.world.chunk;

import engine.strata.api.data.DataContainer;
import engine.strata.api.data.PersistentDataHolder;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.world.block.BlockState;
import engine.strata.common.world.block.BlockStates;
import engine.strata.common.world.block.data.ChunkBlockData;

/**
 * A standalone {@code 32×32×32} voxel cube at a fixed chunk coordinate. Addressed on all
 * three axes, so vertical adjacency is a genuine chunk-to-chunk relationship and the
 * neighbour set spans all six directions — which is what lets the mesher cull faces across
 * vertical boundaries as well as horizontal ones.
 *
 * <p>Voxels live in a {@link PalettedContainer} of block-state ids: a palette of the states
 * actually present, plus per-voxel indices packed at the narrowest width that palette
 * allows. A chunk holding a handful of states costs about 16 KiB, and a uniform one
 * allocates no voxel array at all and answers reads from a single value.
 *
 * <p>Neighbour references are cached after generation, so meshing needs no manager lookup.
 */
public final class Chunk implements PersistentDataHolder {

    /** Edge length of a chunk in blocks. */
    public static final int SIZE = 32;

    /** Blocks per horizontal layer ({@code SIZE * SIZE}). */
    public static final int AREA = SIZE * SIZE;

    /** Total blocks in a chunk ({@code SIZE³}). */
    public static final int VOLUME = SIZE * SIZE * SIZE;

    private final int chunkX;
    private final int chunkY;
    private final int chunkZ;

    private final PalettedContainer states;

    private boolean empty = true;

    private volatile boolean generated = false;

    /**
     * Set once a gameplay write has changed this chunk away from what generation produced,
     * meaning it must be written to disk before it is unloaded.
     *
     * <p>Marked by {@link ChunkManager}'s world-coordinate write methods, the funnel every
     * gameplay edit passes through. Generation deliberately bypasses them and writes
     * straight to {@link #setBlock}, so a freshly generated chunk is <em>not</em> dirty: it
     * can be reproduced from the seed for free.
     */
    private volatile boolean dirty = false;

    /**
     * Addon data attached to this chunk, or {@code null} until something asks for it. Null
     * rather than an empty container because the overwhelming majority of chunks carry
     * none, across a loaded volume of thousands.
     */
    private DataContainer persistentData;

    /**
     * Per-block unbounded data — chest contents, sign text — or {@code null} until a block
     * in this chunk needs some. Lazy for the same reason.
     */
    private ChunkBlockData blockData;

    /**
     * Set once this chunk has been unloaded and is no longer part of the world.
     *
     * <p>A chunk can be released while a worker is mid-operation on it: unloading runs on
     * the streaming executor, generation on {@code StrataChunkGen} and meshing on
     * {@code StrataChunkMesh}, none holding the chunk manager's monitor. Rather than
     * prevent the overlap, release is made harmless and workers consult this flag before
     * publishing.
     */
    private volatile boolean released = false;

    private volatile Chunk northNeighbor;
    private volatile Chunk southNeighbor;
    private volatile Chunk eastNeighbor;
    private volatile Chunk westNeighbor;
    private volatile Chunk topNeighbor;
    private volatile Chunk bottomNeighbor;

    // ===============================================================
    // Construction
    // ===============================================================

    /** Creates an all-air chunk at the given chunk-space coordinates. */
    public Chunk(int chunkX, int chunkY, int chunkZ) {
        this.chunkX = chunkX;
        this.chunkY = chunkY;
        this.chunkZ = chunkZ;

        BlockStates.requireBuilt("Chunk");
        this.states = new PalettedContainer(
                VOLUME, BlockStates.defaultStateIdOf(BlockRegistry.AIR.getNumericId()));
    }

    /** Packs chunk-local coordinates into a single voxel index. */
    private static int voxelIndex(int x, int y, int z) {
        return (y * AREA) + (z * SIZE) + x;
    }

    // ===============================================================
    // Block Access
    // ===============================================================

    /** The block numeric id at world coordinates, converted into this chunk's frame. */
    public short getBlockWorld(int worldX, int worldY, int worldZ) {
        int localX = worldX - (chunkX * SIZE);
        int localY = worldY - (chunkY * SIZE);
        int localZ = worldZ - (chunkZ * SIZE);
        return getBlock(localX, localY, localZ);
    }

    /** The block numeric id at chunk-local coordinates, or air if out of bounds. */
    public short getBlock(int x, int y, int z) {
        if (x < 0 || x >= SIZE || y < 0 || y >= SIZE || z < 0 || z >= SIZE) {
            return BlockRegistry.AIR.getNumericId();
        }
        return BlockStates.blockIdOf(states.get(voxelIndex(x, y, z)));
    }

    /** The state at chunk-local coordinates, or air's default state if out of bounds. */
    public BlockState getState(int x, int y, int z) {
        if (x < 0 || x >= SIZE || y < 0 || y >= SIZE || z < 0 || z >= SIZE) {
            return BlockRegistry.AIR.getDefaultState();
        }
        BlockState state = BlockStates.byGlobalId(states.get(voxelIndex(x, y, z)));
        return state != null ? state : BlockRegistry.AIR.getDefaultState();
    }

    /**
     * Sets the full block state at chunk-local coordinates — the state-aware counterpart of
     * {@link #setBlock}, which means the same thing in its default state.
     */
    public void setState(int x, int y, int z, BlockState state) {
        if (state == null) {
            return;
        }
        setStateId(x, y, z, state.getGlobalId());
    }

    /**
     * Sets a block at chunk-local coordinates, expanding or re-collapsing the compression
     * as needed. Out-of-bounds coordinates are ignored.
     */
    public void setBlock(int x, int y, int z, short blockId) {
        if (x < 0 || x >= SIZE || y < 0 || y >= SIZE || z < 0 || z >= SIZE) {
            return;
        }
        setStateIdInternal(x, y, z, BlockStates.defaultStateIdOf(blockId));
    }

    private void setStateId(int x, int y, int z, int stateId) {
        if (x < 0 || x >= SIZE || y < 0 || y >= SIZE || z < 0 || z >= SIZE) {
            return;
        }
        setStateIdInternal(x, y, z, stateId);
    }

    private void setStateIdInternal(int x, int y, int z, int stateId) {
        states.set(voxelIndex(x, y, z), stateId);
        refreshEmptiness();
    }

    /** Sets a block by world coordinates. */
    public void setBlockWorld(int worldX, int worldY, int worldZ, short blockId) {
        int localX = worldX - (chunkX * SIZE);
        int localY = worldY - (chunkY * SIZE);
        int localZ = worldZ - (chunkZ * SIZE);
        setBlock(localX, localY, localZ, blockId);
    }

    /**
     * Recomputes whether this chunk is entirely air. Neither path scans the volume: a
     * uniform chunk answers from its single value, and a varied one cannot be empty.
     */
    private void refreshEmptiness() {
        if (states.isUniform()) {
            empty = states.uniformValue()
                    == BlockStates.defaultStateIdOf(BlockRegistry.AIR.getNumericId());
        } else {
            empty = false;
        }
    }

    /** Fills a chunk-local region, clamped to the cube on all three axes. */
    public void fill(int startX, int startY, int startZ,
                     int endX, int endY, int endZ, short blockId) {
        for (int y = startY; y <= endY && y < SIZE; y++) {
            for (int z = startZ; z <= endZ && z < SIZE; z++) {
                for (int x = startX; x <= endX && x < SIZE; x++) {
                    setBlock(x, y, z, blockId);
                }
            }
        }
    }

    // ===============================================================
    // Persistence
    // ===============================================================

    /**
     * Marks this chunk as changed from what generation produced, so it is written to disk
     * before it leaves the world. Called from the gameplay write funnel in
     * {@link ChunkManager}, never from generation.
     */
    public void markDirty() {
        dirty = true;
    }

    /** Whether this chunk holds edits not yet written to disk. */
    public boolean isDirty() {
        return dirty;
    }

    /** Clears the dirty mark once a capture of this chunk has been handed to storage. */
    public void clearDirty() {
        dirty = false;
    }

    /**
     * The addon data attached to this chunk, allocated on first use.
     *
     * <p><b>Marks the chunk dirty.</b> A container handed out cannot report back when it is
     * written to, so asking for it is taken as intent to change it: over-saving costs a few
     * kilobytes, under-saving loses the data. Test with {@link #hasPersistentData()}
     * instead when that is all that is wanted.
     */
    @Override
    public DataContainer persistentData() {
        if (persistentData == null) {
            persistentData = DataContainer.create();
        }
        markDirty();
        return persistentData;
    }

    @Override
    public boolean hasPersistentData() {
        return persistentData != null && !persistentData.isEmpty();
    }

    /**
     * The live per-block data channels, allocated on first use. Marks the chunk dirty, for
     * the same reason {@link #persistentData()} does.
     */
    public ChunkBlockData blockData() {
        if (blockData == null) {
            blockData = new ChunkBlockData();
        }
        markDirty();
        return blockData;
    }

    /**
     * The per-block data channels, or {@code null} if this chunk has none. The read path:
     * neither allocates nor marks the chunk dirty.
     */
    public ChunkBlockData peekBlockData() {
        return blockData;
    }

    /** Whether any block in this chunk holds channel data. */
    public boolean hasBlockData() {
        return blockData != null && !blockData.isEmpty();
    }

    /**
     * Copies this chunk's voxel storage into an immutable snapshot the save thread can
     * compress and write without holding the chunk.
     *
     * <p>Cheap enough to run on the streaming thread inside the chunk manager's monitor —
     * a uniform chunk copies one int, the worst case is a 32 KiB array clone — and that
     * matters, because taking the copy synchronously at unload is what makes save ordering
     * correct.
     */
    public ChunkSnapshot capture() {
        ChunkSnapshot snapshot = states.isUniform()
                ? ChunkSnapshot.uniform(chunkX, chunkY, chunkZ, states.uniformValue())
                : ChunkSnapshot.paletted(chunkX, chunkY, chunkZ,
                        states.copyPalette(), states.bitsPerEntry(), states.copyIndices());

        /*
         * Copied, not shared. The snapshot outlives this call and is compressed on
         * another thread while gameplay keeps editing the live containers.
         */
        return snapshot.withExtras(
                hasPersistentData() ? persistentData.copy() : null,
                hasBlockData() ? ChunkBlockData.CODEC.toContainer(blockData) : null);
    }

    /**
     * Replaces this chunk's contents with a snapshot read back from storage. The snapshot's
     * state ids must already be translated into the live id space; this does no remapping.
     *
     * @throws IllegalArgumentException if the snapshot is for a different coordinate.
     */
    public void restore(ChunkSnapshot snapshot) {
        if (snapshot.chunkX() != chunkX || snapshot.chunkY() != chunkY
                || snapshot.chunkZ() != chunkZ) {
            throw new IllegalArgumentException(
                    "Cannot restore " + snapshot + " into chunk ["
                    + chunkX + ", " + chunkY + ", " + chunkZ + "]");
        }

        if (snapshot.isUniform()) {
            states.fill(snapshot.uniformStateId());
        } else {
            states.load(snapshot.palette(), snapshot.bitsPerEntry(), snapshot.indices());
        }

        this.persistentData = snapshot.persistentData();
        this.blockData = snapshot.blockData() == null
                ? null : ChunkBlockData.CODEC.decode(snapshot.blockData());

        refreshEmptiness();
        /*
         * Assigned directly rather than through the accessors, which would mark the
         * chunk dirty: what it now holds is exactly what is on disk.
         */
        dirty = false;
    }

    // ===============================================================
    // Query
    // ===============================================================

    /** Whether every voxel is air. */
    public boolean isEmpty() {
        return empty;
    }

    /** Whether every voxel holds the same state. */
    public boolean isUniform() {
        return states.isUniform();
    }

    /** The uniform block id, or air if not uniform. */
    public short getUniformBlockId() {
        return states.isUniform()
                ? BlockStates.blockIdOf(states.uniformValue())
                : BlockRegistry.AIR.getNumericId();
    }

    /** How many distinct states this chunk currently holds. */
    public int getPaletteSize() {
        return states.paletteSize();
    }

    /** The width of one packed voxel index in bits, or {@code 0} while uniform. */
    public int getBitsPerVoxel() {
        return states.bitsPerEntry();
    }

    /**
     * Drops back to the uniform representation if the chunk's variety has gone, releasing
     * the voxel array, and reports whether it collapsed. Scans the volume, so it belongs on
     * edit paths rather than reads.
     */
    public boolean tryCompact() {
        boolean collapsed = states.tryCollapse();
        if (collapsed) {
            refreshEmptiness();
        }
        return collapsed;
    }

    /**
     * The {@code [minY, maxY]} world-space block range this cube spans, or {@code null} if
     * the chunk is empty.
     */
    public int[] getYRange() {
        if (empty) {
            return null;
        }
        int minY = chunkY * SIZE;
        return new int[]{minY, minY + SIZE - 1};
    }

    /** An approximate heap footprint of this chunk's voxel data, in bytes. */
    public int getMemoryUsage() {
        return states.byteSize();
    }

    // ===============================================================
    // Identity & Mesh State
    // ===============================================================

    public int getChunkX() {
        return chunkX;
    }

    public int getChunkY() {
        return chunkY;
    }

    public int getChunkZ() {
        return chunkZ;
    }

    public boolean isGenerated() {
        return generated;
    }

    public void setGenerated(boolean generated) {
        this.generated = generated;
    }

    // ===============================================================
    // Neighbours
    // ===============================================================

    public void setNeighbor(ChunkDirection chunkDirection, Chunk neighbor) {
        switch (chunkDirection) {
            case NORTH -> northNeighbor = neighbor;
            case SOUTH -> southNeighbor = neighbor;
            case EAST -> eastNeighbor = neighbor;
            case WEST -> westNeighbor = neighbor;
            case TOP -> topNeighbor = neighbor;
            case BOTTOM -> bottomNeighbor = neighbor;
        }
    }

    public Chunk neighbor(ChunkDirection chunkDirection) {
        return switch (chunkDirection) {
            case NORTH -> northNeighbor;
            case SOUTH -> southNeighbor;
            case EAST -> eastNeighbor;
            case WEST -> westNeighbor;
            case TOP -> topNeighbor;
            case BOTTOM -> bottomNeighbor;
        };
    }

    public boolean hasAllNeighbors() {
        return northNeighbor != null && southNeighbor != null &&
                eastNeighbor != null && westNeighbor != null &&
                topNeighbor != null && bottomNeighbor != null;
    }

    /**
     * Marks this chunk unloaded and drops its neighbour references so it can be collected.
     *
     * <p><strong>Must not free the voxel storage.</strong> By this point the chunk is out
     * of the cache, detached from its region and unreachable from anything long-lived, so
     * the whole graph is collectable as one unit and freeing buys nothing. What it costs is
     * the one reference that remains — a worker holding this chunk on its stack, reading
     * and writing voxels without the chunk manager's monitor, which a freed array turns
     * into an intermittent {@code NullPointerException} part-way through a chunk's terrain
     * or its mesh.
     *
     * <p>Leaving the storage keeps a released chunk alive until the worker finishes,
     * bounded by one chunk per generator thread plus the mesh queue depth. Workers check
     * {@link #isReleased()} before publishing, so the work is discarded rather than applied
     * to a chunk that has left the world.
     */
    public void release() {
        released = true;
        northNeighbor = null;
        southNeighbor = null;
        eastNeighbor = null;
        westNeighbor = null;
        topNeighbor = null;
        bottomNeighbor = null;
    }

    /**
     * Whether this chunk has been unloaded. Work in flight when it becomes true must be
     * discarded rather than published.
     */
    public boolean isReleased() {
        return released;
    }

    @Override
    public String toString() {
        return String.format("Chunk[%d, %d, %d] (memory: %d KB)",
                chunkX, chunkY, chunkZ, getMemoryUsage() / 1024);
    }

    public enum ChunkDirection {
        NORTH, SOUTH, EAST, WEST, TOP, BOTTOM
    }

}
