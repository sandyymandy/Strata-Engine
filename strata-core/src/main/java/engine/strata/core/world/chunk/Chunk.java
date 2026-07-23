package engine.strata.core.world.chunk;

import engine.strata.core.registries.BlockRegistry;

import java.util.Arrays;

// ===============================================================
// Chunk
// ===============================================================

/**
 * A standalone, uniform {@code 32×32×32} voxel volume at a fixed chunk
 * coordinate {@code (chunkX, chunkY, chunkZ)}.
 *
 * <p>This is the unified cube that replaces the former column-of-subchunks
 * design: the old {@code SubChunk} class and its {@code ConcurrentHashMap}
 * layout are gone, and a chunk now owns exactly one cube of blocks addressed on
 * all three axes. Vertical adjacency is a genuine chunk-to-chunk neighbour
 * relationship, so the neighbour set spans all six directions
 * ({@link ChunkDirection#NORTH NORTH}, {@link ChunkDirection#SOUTH SOUTH},
 * {@link ChunkDirection#EAST EAST}, {@link ChunkDirection#WEST WEST},
 * {@link ChunkDirection#TOP TOP}, {@link ChunkDirection#BOTTOM BOTTOM}) to let
 * the mesher cull faces across vertical boundaries.
 *
 * <p>Memory is minimized with two levels of uniform compression carried over
 * from the original subchunk storage:
 * <ul>
 *   <li>The whole chunk collapses to a single block id when every voxel is
 *       identical ({@code uniform}); a uniform air chunk costs almost nothing
 *       and is never expanded into a full array.</li>
 *   <li>When non-uniform, each of the 32 horizontal Y-layers independently
 *       collapses to a single {@code short} or expands to a 1024-entry array,
 *       and re-collapses automatically the moment it becomes uniform again.</li>
 * </ul>
 *
 * <p>Optional per-voxel block-state data is allocated lazily and only when a
 * non-default state is written. Neighbour references are cached after generation
 * so the mesher can cull faces across chunk boundaries without a manager lookup.
 */
public final class Chunk {

    /** Edge length of a chunk in blocks. */
    public static final int SIZE = 32;

    /** Blocks per horizontal layer ({@code SIZE * SIZE}). */
    public static final int AREA = SIZE * SIZE;

    /** Total blocks in a chunk ({@code SIZE³}). */
    public static final int VOLUME = SIZE * SIZE * SIZE;

    private final int chunkX;
    private final int chunkY;
    private final int chunkZ;

    private final ChunkLayer[] layers = new ChunkLayer[SIZE];

    private int[] blockStates = null;

    private boolean empty = true;
    private boolean uniform = true;
    private short uniformBlockId = 0;

    private volatile boolean needsRemesh = true;
    private volatile boolean generated = false;

    private volatile Chunk northNeighbor;
    private volatile Chunk southNeighbor;
    private volatile Chunk eastNeighbor;
    private volatile Chunk westNeighbor;
    private volatile Chunk topNeighbor;
    private volatile Chunk bottomNeighbor;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates an all-air chunk at the given chunk-space coordinates.
     *
     * @param chunkX chunk X.
     * @param chunkY chunk Y.
     * @param chunkZ chunk Z.
     */
    public Chunk(int chunkX, int chunkY, int chunkZ) {
        this.chunkX = chunkX;
        this.chunkY = chunkY;
        this.chunkZ = chunkZ;

        for (int y = 0; y < SIZE; y++) {
            layers[y] = new ChunkLayer(BlockRegistry.AIR.getNumericId());
        }
    }

    // ===============================================================
    // Block Access
    // ===============================================================

    /**
     * Gets a block by world coordinates, converting each axis to this chunk's
     * local frame.
     *
     * @param worldX world X.
     * @param worldY world Y.
     * @param worldZ world Z.
     * @return the block numeric id.
     */
    public short getBlockWorld(int worldX, int worldY, int worldZ) {
        int localX = worldX - (chunkX * SIZE);
        int localY = worldY - (chunkY * SIZE);
        int localZ = worldZ - (chunkZ * SIZE);
        return getBlock(localX, localY, localZ);
    }

    /**
     * Gets a block at chunk-local coordinates.
     *
     * @param x local X (0-31).
     * @param y local Y (0-31).
     * @param z local Z (0-31).
     * @return the block numeric id, or air if out of bounds.
     */
    public short getBlock(int x, int y, int z) {
        if (x < 0 || x >= SIZE || y < 0 || y >= SIZE || z < 0 || z >= SIZE) {
            return BlockRegistry.AIR.getNumericId();
        }
        if (uniform) {
            return uniformBlockId;
        }
        return layers[y].getBlock(x, z);
    }

    /**
     * Sets a block at chunk-local coordinates, expanding or re-collapsing the
     * compression as needed and flagging neighbours for remesh when a boundary
     * voxel changes.
     *
     * @param x       local X (0-31).
     * @param y       local Y (0-31).
     * @param z       local Z (0-31).
     * @param blockId the block numeric id to store.
     */
    public void setBlock(int x, int y, int z, short blockId) {
        if (x < 0 || x >= SIZE || y < 0 || y >= SIZE || z < 0 || z >= SIZE) {
            return;
        }
        if (uniform && blockId != uniformBlockId) {
            expandToLayers();
        }
        layers[y].setBlock(x, z, blockId);
        checkEmpty();
        checkUniform();

        setNeedsRemesh(true);

        if (x == 0 && westNeighbor != null) westNeighbor.needsRemesh = true;
        if (x == SIZE - 1 && eastNeighbor != null) eastNeighbor.needsRemesh = true;
        if (z == 0 && northNeighbor != null) northNeighbor.needsRemesh = true;
        if (z == SIZE - 1 && southNeighbor != null) southNeighbor.needsRemesh = true;
        if (y == 0 && bottomNeighbor != null) bottomNeighbor.needsRemesh = true;
        if (y == SIZE - 1 && topNeighbor != null) topNeighbor.needsRemesh = true;
    }

    /**
     * Sets a block by world coordinates.
     *
     * @param worldX  world X.
     * @param worldY  world Y.
     * @param worldZ  world Z.
     * @param blockId the block numeric id.
     */
    public void setBlockWorld(int worldX, int worldY, int worldZ, short blockId) {
        int localX = worldX - (chunkX * SIZE);
        int localY = worldY - (chunkY * SIZE);
        int localZ = worldZ - (chunkZ * SIZE);
        setBlock(localX, localY, localZ, blockId);
    }

    /**
     * Expands the uniform whole-chunk representation into per-layer storage,
     * seeding each layer with the previous uniform block.
     */
    private void expandToLayers() {
        short previous = uniformBlockId;
        uniform = false;
        for (int y = 0; y < SIZE; y++) {
            if (layers[y].isUniform() && layers[y].getUniformBlock() != previous) {
                layers[y] = new ChunkLayer(previous);
            }
        }
    }

    private void checkEmpty() {
        short air = BlockRegistry.AIR.getNumericId();
        if (uniform) {
            empty = (uniformBlockId == air);
            return;
        }
        for (ChunkLayer layer : layers) {
            if (!layer.isUniform() || layer.getUniformBlock() != air) {
                empty = false;
                return;
            }
        }
        empty = true;
    }

    private void checkUniform() {
        if (uniform) {
            return;
        }
        short first = layers[0].isUniform() ? layers[0].getUniformBlock() : layers[0].getBlock(0, 0);
        for (ChunkLayer layer : layers) {
            if (!layer.isUniform() || layer.getUniformBlock() != first) {
                uniform = false;
                return;
            }
        }
        uniform = true;
        uniformBlockId = first;
    }

    // ===============================================================
    // Block States (lazily allocated)
    // ===============================================================

    /**
     * Gets the block state at chunk-local coordinates.
     *
     * @param x local X (0-31).
     * @param y local Y (0-31).
     * @param z local Z (0-31).
     * @return the state, or {@code 0} if none is stored.
     */
    public int getBlockState(int x, int y, int z) {
        if (blockStates == null) {
            return 0;
        }
        return blockStates[(y * AREA) + (z * SIZE) + x];
    }

    /**
     * Sets the block state at chunk-local coordinates, allocating the state
     * array on first non-default write.
     *
     * @param x     local X (0-31).
     * @param y     local Y (0-31).
     * @param z     local Z (0-31).
     * @param state the state to store.
     */
    public void setBlockState(int x, int y, int z, int state) {
        if (state == 0 && blockStates == null) {
            return;
        }
        if (blockStates == null) {
            blockStates = new int[VOLUME];
        }
        blockStates[(y * AREA) + (z * SIZE) + x] = state;
    }

    /**
     * Fills a chunk-local region with a specific block. Bounds are clamped to
     * the cube on all three axes.
     */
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
    // Query
    // ===============================================================

    /** @return {@code true} if every voxel is air. */
    public boolean isEmpty() {
        return empty;
    }

    /** @return {@code true} if every voxel is the same block. */
    public boolean isUniform() {
        return uniform;
    }

    /** @return the uniform block id, or air if not uniform. */
    public short getUniformBlockId() {
        return uniform ? uniformBlockId : BlockRegistry.AIR.getNumericId();
    }

    public boolean hasBlockStates() {
        return blockStates != null;
    }

    /**
     * @return the {@code [minY, maxY]} world-space block range this chunk cube
     *         spans, or {@code null} if the chunk is empty.
     */
    public int[] getYRange() {
        if (empty) {
            return null;
        }
        int minY = chunkY * SIZE;
        return new int[]{minY, minY + SIZE - 1};
    }

    /** @return an approximate heap footprint of this chunk in bytes. */
    public int getMemoryUsage() {
        int usage = layers.length * 4;
        for (ChunkLayer layer : layers) {
            usage += layer.getMemoryUsage();
        }
        if (blockStates != null) {
            usage += blockStates.length * 4;
        }
        return usage;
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

    public boolean needsRemesh() {
        return needsRemesh;
    }

    public void setNeedsRemesh(boolean needsRemesh) {
        this.needsRemesh = needsRemesh;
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
     * Clears all voxel data and neighbour references so the chunk can be
     * garbage-collected after unloading.
     */
    public void clear() {
        Arrays.fill(layers, null);
        blockStates = null;
        northNeighbor = null;
        southNeighbor = null;
        eastNeighbor = null;
        westNeighbor = null;
        topNeighbor = null;
        bottomNeighbor = null;
    }

    @Override
    public String toString() {
        return String.format("Chunk[%d, %d, %d] (memory: %d KB)",
                chunkX, chunkY, chunkZ, getMemoryUsage() / 1024);
    }

    /**
     * The six chunk neighbour directions. Vertical adjacency
     * ({@link #TOP}/{@link #BOTTOM}) is now a genuine chunk-to-chunk
     * relationship because each chunk is an independent cube, letting the mesher
     * cull faces across vertical boundaries.
     */
    public enum ChunkDirection {
        NORTH, SOUTH, EAST, WEST, TOP, BOTTOM
    }

    // ===============================================================
    // Inner Types
    // ===============================================================

    /**
     * A single horizontal Y-layer within a chunk: either uniform (one block id)
     * or a dense 1024-entry array, transparently re-collapsing to uniform when
     * all entries become equal.
     */
    private static final class ChunkLayer {

        private boolean uniform;
        private short uniformBlock;
        private short[] blocks;

        ChunkLayer(short blockId) {
            this.uniform = true;
            this.uniformBlock = blockId;
        }

        short getBlock(int x, int z) {
            if (uniform) {
                return uniformBlock;
            }
            return blocks[z * SIZE + x];
        }

        void setBlock(int x, int z, short blockId) {
            if (uniform) {
                if (blockId == uniformBlock) {
                    return;
                }
                blocks = new short[AREA];
                Arrays.fill(blocks, uniformBlock);
                uniform = false;
            }
            blocks[z * SIZE + x] = blockId;
            checkUniform();
        }

        private void checkUniform() {
            if (uniform || blocks == null) {
                return;
            }
            short first = blocks[0];
            for (short block : blocks) {
                if (block != first) {
                    return;
                }
            }
            uniform = true;
            uniformBlock = first;
            blocks = null;
        }

        boolean isUniform() {
            return uniform;
        }

        short getUniformBlock() {
            return uniformBlock;
        }

        int getMemoryUsage() {
            return uniform ? 3 : (3 + AREA * 2);
        }
    }
}
