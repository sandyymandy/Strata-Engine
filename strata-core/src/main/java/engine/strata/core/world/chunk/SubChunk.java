package engine.strata.core.world.chunk;

import engine.strata.core.registries.BlockRegistry;

import java.util.Arrays;

// ===============================================================
// SubChunk
// ===============================================================

/**
 * A 32×32×32 volume of blocks, the unit of vertical allocation within a
 * {@link Chunk}.
 *
 * <p>Memory is minimized with two levels of uniform compression, preserved from
 * the original StrataEngine implementation:
 * <ul>
 *   <li>The whole subchunk collapses to a single block id when every voxel is
 *       identical ({@code isUniform}); a uniform air subchunk costs almost
 *       nothing and is never allocated into a full array.</li>
 *   <li>When non-uniform, each of the 32 horizontal Y-layers independently
 *       collapses to a single {@code short} or expands to a 1024-entry array,
 *       and re-collapses automatically the moment it becomes uniform again.</li>
 * </ul>
 *
 * <p>The result is that flat terrain, solid stone, and empty air all cost a tiny
 * constant amount, while only genuinely varied layers pay for a dense array.
 * Optional per-voxel block-state data is allocated lazily and only when a
 * non-default state is written.
 */
public final class SubChunk {

    /** Edge length of a subchunk in blocks. */
    public static final int SIZE = 32;

    /** Blocks per horizontal layer ({@code SIZE * SIZE}). */
    public static final int AREA = SIZE * SIZE;

    /** Total blocks in a subchunk ({@code SIZE³}). */
    public static final int VOLUME = SIZE * SIZE * SIZE;

    private final ChunkLayer[] layers = new ChunkLayer[SIZE];

    private int[] blockStates = null;

    private final int subChunkX;
    private final int subChunkY;
    private final int subChunkZ;

    private boolean empty = true;
    private boolean uniform = true;
    private short uniformBlockId = 0;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates an all-air subchunk at the given subchunk-space coordinates.
     *
     * @param subChunkX subchunk X (chunk X).
     * @param subChunkY subchunk Y level ({@code floorDiv(worldY, SIZE)}).
     * @param subChunkZ subchunk Z (chunk Z).
     */
    public SubChunk(int subChunkX, int subChunkY, int subChunkZ) {
        this.subChunkX = subChunkX;
        this.subChunkY = subChunkY;
        this.subChunkZ = subChunkZ;

        // Initialize all layers as air
        for (int y = 0; y < SIZE; y++) {
            layers[y] = new ChunkLayer(BlockRegistry.AIR.getNumericId());
        }
    }

    // ===============================================================
    // Block Access
    // ===============================================================

    /**
     * Gets the block id at local coordinates.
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
     * Sets the block id at local coordinates, expanding or re-collapsing the
     * compression as needed.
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
    }

    /**
     * Expands the uniform whole-subchunk representation into per-layer storage,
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
     * Gets the block state at local coordinates.
     *
     * @param x local X.
     * @param y local Y.
     * @param z local Z.
     * @return the state, or {@code 0} if none is stored.
     */
    public int getBlockState(int x, int y, int z) {
        if (blockStates == null) {
            return 0;
        }
        return blockStates[(y * AREA) + (z * SIZE) + x];
    }

    /**
     * Sets the block state at local coordinates, allocating the state array on
     * first non-default write.
     *
     * @param x     local X.
     * @param y     local Y.
     * @param z     local Z.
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

    // ===============================================================
    // Flags & Metrics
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

    public int getSubChunkX() {
        return subChunkX;
    }

    public int getSubChunkY() {
        return subChunkY;
    }

    public int getSubChunkZ() {
        return subChunkZ;
    }

    /**
     * Estimates the heap footprint of this subchunk in bytes, for the world
     * memory report.
     *
     * @return an approximate byte count.
     */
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
    // Inner Types
    // ===============================================================

    /**
     * A single horizontal Y-layer within a subchunk: either uniform (one block
     * id) or a dense 1024-entry array, transparently re-collapsing to uniform
     * when all entries become equal.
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
