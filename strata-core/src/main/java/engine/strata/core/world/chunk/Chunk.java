package engine.strata.core.world.chunk;

import engine.strata.core.registries.BlockRegistry;

import java.util.concurrent.ConcurrentHashMap;

// ===============================================================
// Chunk
// ===============================================================

/**
 * A vertical column of {@link SubChunk SubChunks} at a fixed {@code (chunkX,
 * chunkZ)}, providing effectively infinite height in both directions.
 *
 * <p>Subchunks are held in a {@link ConcurrentHashMap} keyed by
 * {@code floorDiv(worldY, SIZE)}, so a subchunk is allocated only when a
 * non-air block is written into its Y-range, and is removed again the moment it
 * becomes empty. This is the mechanism behind infinite positive <em>and</em>
 * negative height without wasting memory on empty space &mdash; a floor limit,
 * if any, is a policy the generator enforces, not a storage constraint.
 * {@link Math#floorDiv(int, int)} and {@link Math#floorMod(int, int)} make the
 * negative-Y addressing correct.
 *
 * <p>Horizontal neighbour references are cached after generation so the mesher
 * can cull faces across chunk boundaries without a manager lookup.
 */
public final class Chunk {

    private final int chunkX;
    private final int chunkZ;

    private final ConcurrentHashMap<Integer, SubChunk> subChunks = new ConcurrentHashMap<>();

    private volatile boolean needsRemesh = true;
    private volatile boolean generated = false;

    private volatile Chunk northNeighbor;
    private volatile Chunk southNeighbor;
    private volatile Chunk eastNeighbor;
    private volatile Chunk westNeighbor;

    // ===============================================================
    // Construction
    // ===============================================================

    public Chunk(int chunkX, int chunkZ) {
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
    }

    // ===============================================================
    // Block Access
    // ===============================================================

    /**
     * Gets a block by world coordinates, converting X/Z to this chunk's local
     * frame.
     *
     * @param worldX world X.
     * @param worldY world Y (absolute, may be negative).
     * @param worldZ world Z.
     * @return the block numeric id.
     */
    public short getBlockWorld(int worldX, int worldY, int worldZ) {
        int localX = worldX - (chunkX * SubChunk.SIZE);
        int localZ = worldZ - (chunkZ * SubChunk.SIZE);
        return getBlock(localX, worldY, localZ);
    }

    /**
     * Gets a block at chunk-local X/Z and absolute world Y.
     *
     * @param x local X (0-31).
     * @param y world Y (absolute, may be negative).
     * @param z local Z (0-31).
     * @return the block numeric id, or air if absent.
     */
    public short getBlock(int x, int y, int z) {
        if (x < 0 || x >= SubChunk.SIZE || z < 0 || z >= SubChunk.SIZE) {
            return BlockRegistry.AIR.getNumericId();
        }
        int subChunkY = Math.floorDiv(y, SubChunk.SIZE);
        SubChunk subChunk = subChunks.get(subChunkY);
        if (subChunk == null) {
            return BlockRegistry.AIR.getNumericId();
        }
        return subChunk.getBlock(x, Math.floorMod(y, SubChunk.SIZE), z);
    }

    /**
     * Sets a block at chunk-local X/Z and absolute world Y, allocating the
     * subchunk on demand and freeing it if it becomes empty.
     *
     * @param x       local X (0-31).
     * @param y       world Y (absolute, may be negative).
     * @param z       local Z (0-31).
     * @param blockId the block numeric id.
     */
    public void setBlock(int x, int y, int z, short blockId) {
        if (x < 0 || x >= SubChunk.SIZE || z < 0 || z >= SubChunk.SIZE) {
            return;
        }
        int subChunkY = Math.floorDiv(y, SubChunk.SIZE);
        int localY = Math.floorMod(y, SubChunk.SIZE);

        if (blockId == BlockRegistry.AIR.getNumericId() && !subChunks.containsKey(subChunkY)) {
            return;
        }

        SubChunk subChunk = subChunks.computeIfAbsent(subChunkY,
                key -> new SubChunk(chunkX, key, chunkZ));
        subChunk.setBlock(x, localY, z, blockId);

        if (subChunk.isEmpty()) {
            subChunks.remove(subChunkY);
        }

        setNeedsRemesh(true);

        if (x == 0 && westNeighbor != null) westNeighbor.needsRemesh = true;
        if (x == SubChunk.SIZE - 1 && eastNeighbor != null) eastNeighbor.needsRemesh = true;
        if (z == 0 && northNeighbor != null) northNeighbor.needsRemesh = true;
        if (z == SubChunk.SIZE - 1 && southNeighbor != null) southNeighbor.needsRemesh = true;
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
        int localX = worldX - (chunkX * SubChunk.SIZE);
        int localZ = worldZ - (chunkZ * SubChunk.SIZE);
        setBlock(localX, worldY, localZ, blockId);
    }

    /**
     * Gets block state at local coordinates.
     */
    public int getBlockState(int x, int y, int z) {
        int subChunkY = Math.floorDiv(y, SubChunk.SIZE);
        SubChunk subChunk = subChunks.get(subChunkY);

        if (subChunk == null) {
            return 0;
        }

        int localY = Math.floorMod(y, SubChunk.SIZE);
        return subChunk.getBlockState(x, localY, z);
    }

    /**
     * Sets block state at local coordinates.
     */
    public void setBlockState(int x, int y, int z, int state) {
        int subChunkY = Math.floorDiv(y, SubChunk.SIZE);

        // Get or create subchunk (states require a subchunk to exist)
        SubChunk subChunk = subChunks.computeIfAbsent(subChunkY,
                key -> new SubChunk(chunkX, key, chunkZ));

        int localY = Math.floorMod(y, SubChunk.SIZE);
        subChunk.setBlockState(x, localY, z, state);
    }

    /**
     * Fills a region with a specific block.
     */
    public void fill(int startX, int startY, int startZ,
                     int endX, int endY, int endZ, short blockId) {
        for (int y = startY; y <= endY; y++) {
            for (int z = startZ; z <= endZ && z < SubChunk.SIZE; z++) {
                for (int x = startX; x <= endX && x < SubChunk.SIZE; x++) {
                    setBlock(x, y, z, blockId);
                }
            }
        }
    }

    // ===============================================================
    // Query
    // ===============================================================

    /**
     * @return the {@code [minY, maxY]} block range spanned by allocated
     *         subchunks, or {@code null} if the chunk is empty.
     */
    public int[] getYRange() {
        if (subChunks.isEmpty()) {
            return null;
        }
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (Integer subChunkY : subChunks.keySet()) {
            int start = subChunkY * SubChunk.SIZE;
            minY = Math.min(minY, start);
            maxY = Math.max(maxY, start + SubChunk.SIZE - 1);
        }
        return new int[]{minY, maxY};
    }

    public boolean isEmpty() {
        return subChunks.isEmpty();
    }

    public int getSubChunkCount() {
        return subChunks.size();
    }

    public SubChunk getSubChunk(int subChunkY) {
        return subChunks.get(subChunkY);
    }

    public Iterable<Integer> getSubChunkLevels() {
        return subChunks.keySet();
    }

    /** @return an approximate heap footprint across all allocated subchunks. */
    public int getMemoryUsage() {
        int usage = 0;
        for (SubChunk subChunk : subChunks.values()) {
            usage += subChunk.getMemoryUsage();
        }
        return usage;
    }

    // ===============================================================
    // Identity & Mesh State
    // ===============================================================

    public int getChunkX() {
        return chunkX;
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
        }
    }

    public Chunk neighbor(ChunkDirection chunkDirection) {
        return switch (chunkDirection) {
            case NORTH -> northNeighbor;
            case SOUTH -> southNeighbor;
            case EAST -> eastNeighbor;
            case WEST -> westNeighbor;
        };
    }

    public boolean hasAllNeighbors() {
        return northNeighbor != null && southNeighbor != null &&
                eastNeighbor != null && westNeighbor != null;
    }

    /**
     * Clears all voxel data and neighbour references so the chunk can be
     * garbage-collected after unloading.
     */
    public void clear() {
        subChunks.clear();
        northNeighbor = null;
        southNeighbor = null;
        eastNeighbor = null;
        westNeighbor = null;
    }

    @Override
    public String toString() {
        return String.format("Chunk[%d, %d] (subchunks: %d, memory: %d KB)",
                chunkX, chunkZ, subChunks.size(), getMemoryUsage() / 1024);
    }

    /**
     * Horizontal neighbour directions. Vertical adjacency is intra-chunk and so
     * is not a neighbour relationship.
     */
    public enum ChunkDirection {
        NORTH, SOUTH, EAST, WEST
    }
}
