package engine.strata.core.world.chunk;

import engine.strata.core.world.block.Blocks;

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
            return Blocks.AIR.numericId();
        }
        int subChunkY = Math.floorDiv(y, SubChunk.SIZE);
        SubChunk subChunk = subChunks.get(subChunkY);
        if (subChunk == null) {
            return Blocks.AIR.numericId();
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

        if (blockId == Blocks.AIR.numericId() && !subChunks.containsKey(subChunkY)) {
            return;
        }

        SubChunk subChunk = subChunks.computeIfAbsent(subChunkY,
                key -> new SubChunk(chunkX, key, chunkZ));
        subChunk.setBlock(x, localY, z, blockId);

        if (subChunk.isEmpty()) {
            subChunks.remove(subChunkY);
        }

        needsRemesh = true;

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

    // ===============================================================
    // Query
    // ===============================================================

    /**
     * @return the {@code [minY, maxY]} block range spanned by allocated
     *         subchunks, or {@code null} if the chunk is empty.
     */
    public int[] yRange() {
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

    public int subChunkCount() {
        return subChunks.size();
    }

    public SubChunk subChunk(int subChunkY) {
        return subChunks.get(subChunkY);
    }

    public Iterable<Integer> subChunkLevels() {
        return subChunks.keySet();
    }

    /** @return an approximate heap footprint across all allocated subchunks. */
    public int memoryUsage() {
        int usage = 0;
        for (SubChunk subChunk : subChunks.values()) {
            usage += subChunk.memoryUsage();
        }
        return usage;
    }

    // ===============================================================
    // Identity & Mesh State
    // ===============================================================

    public int chunkX() {
        return chunkX;
    }

    public int chunkZ() {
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

    public void setNeighbor(Direction direction, Chunk neighbor) {
        switch (direction) {
            case NORTH -> northNeighbor = neighbor;
            case SOUTH -> southNeighbor = neighbor;
            case EAST -> eastNeighbor = neighbor;
            case WEST -> westNeighbor = neighbor;
        }
    }

    public Chunk neighbor(Direction direction) {
        return switch (direction) {
            case NORTH -> northNeighbor;
            case SOUTH -> southNeighbor;
            case EAST -> eastNeighbor;
            case WEST -> westNeighbor;
        };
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

    /**
     * Horizontal neighbour directions. Vertical adjacency is intra-chunk and so
     * is not a neighbour relationship.
     */
    public enum Direction {
        NORTH, SOUTH, EAST, WEST
    }
}
