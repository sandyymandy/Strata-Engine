package engine.strata.core.world.chunk;

import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

// ===============================================================
// ChunkManager
// ===============================================================

/**
 * Owns the loaded set of {@link Chunk Chunks} and drives which chunks should be
 * loaded or unloaded around a moving centre (the camera).
 *
 * <p>Chunks are cached in a {@link ConcurrentHashMap} keyed by a packed 64-bit
 * chunk coordinate, so lookup from the generation, meshing, and render threads
 * is lock-free. Loading expands outward from the centre chunk in square rings
 * within a circular render-distance, giving a natural radiate-from-the-player
 * fill order; unloading drops chunks past the render distance plus a hysteresis
 * buffer so chunks near the edge do not thrash.
 */
public final class ChunkManager {

    private static final Logger LOG = CoreLogger.get(ChunkManager.class);

    private int renderDistance = 12;

    private final ConcurrentHashMap<Long, Chunk> chunkCache = new ConcurrentHashMap<>();
    private final AtomicInteger totalChunks = new AtomicInteger(0);

    // ===============================================================
    // Chunk Access
    // ===============================================================

    public Chunk getChunk(int chunkX, int chunkZ) {
        return chunkCache.get(packChunkKey(chunkX, chunkZ));
    }

    /**
     * Returns the chunk at the given coordinates, creating and caching an empty
     * one if absent.
     *
     * @param chunkX chunk X.
     * @param chunkZ chunk Z.
     * @return the existing or newly created chunk.
     */
    public Chunk getOrCreateChunk(int chunkX, int chunkZ) {
        return chunkCache.computeIfAbsent(packChunkKey(chunkX, chunkZ), key -> {
            totalChunks.incrementAndGet();
            return new Chunk(chunkX, chunkZ);
        });
    }

    public boolean isChunkLoaded(int chunkX, int chunkZ) {
        Chunk chunk = getChunk(chunkX, chunkZ);
        return chunk != null && chunk.isGenerated();
    }

    // ===============================================================
    // Block Access (world coordinates)
    // ===============================================================

    public short getBlock(int worldX, int worldY, int worldZ) {
        Chunk chunk = getChunk(
                Math.floorDiv(worldX, SubChunk.SIZE),
                Math.floorDiv(worldZ, SubChunk.SIZE));
        return chunk == null ? 0 : chunk.getBlockWorld(worldX, worldY, worldZ);
    }

    public void setBlock(int worldX, int worldY, int worldZ, short blockId) {
        Chunk chunk = getOrCreateChunk(
                Math.floorDiv(worldX, SubChunk.SIZE),
                Math.floorDiv(worldZ, SubChunk.SIZE));
        chunk.setBlockWorld(worldX, worldY, worldZ, blockId);
    }

    // ===============================================================
    // Load / Unload Planning
    // ===============================================================

    /**
     * Computes the ordered list of chunk positions to load around a world-space
     * centre: the centre chunk first, then expanding square rings clipped to a
     * circular render distance. Already-loaded chunks are skipped.
     *
     * @param centerX world-space X of the centre.
     * @param centerZ world-space Z of the centre.
     * @return the ordered load list.
     */
    public List<ChunkPos> chunksToLoad(double centerX, double centerZ) {
        List<ChunkPos> chunks = new ArrayList<>();
        int cx = Math.floorDiv((int) Math.floor(centerX), SubChunk.SIZE);
        int cz = Math.floorDiv((int) Math.floor(centerZ), SubChunk.SIZE);

        if (!isChunkLoaded(cx, cz)) {
            chunks.add(new ChunkPos(cx, cz));
        }

        for (int radius = 1; radius <= renderDistance; radius++) {
            for (int x = cx - radius; x <= cx + radius; x++) {
                addIfLoadable(chunks, x, cz - radius, cx, cz);
            }
            for (int z = cz - radius + 1; z <= cz + radius - 1; z++) {
                addIfLoadable(chunks, cx + radius, z, cx, cz);
            }
            for (int x = cx + radius; x >= cx - radius; x--) {
                addIfLoadable(chunks, x, cz + radius, cx, cz);
            }
            for (int z = cz + radius - 1; z >= cz - radius + 1; z--) {
                addIfLoadable(chunks, cx - radius, z, cx, cz);
            }
        }
        return chunks;
    }

    private void addIfLoadable(List<ChunkPos> out, int x, int z, int cx, int cz) {
        if (!isChunkLoaded(x, z) && withinRadius(x, z, cx, cz)) {
            out.add(new ChunkPos(x, z));
        }
    }

    private boolean withinRadius(int chunkX, int chunkZ, int centerX, int centerZ) {
        int dx = chunkX - centerX;
        int dz = chunkZ - centerZ;
        return dx * dx + dz * dz <= renderDistance * renderDistance;
    }

    /**
     * Computes chunks to unload: those beyond the render distance plus a
     * four-chunk hysteresis buffer.
     *
     * @param centerX world-space X of the centre.
     * @param centerZ world-space Z of the centre.
     * @return the positions to unload.
     */
    public List<ChunkPos> chunksToUnload(double centerX, double centerZ) {
        List<ChunkPos> toUnload = new ArrayList<>();
        int cx = Math.floorDiv((int) Math.floor(centerX), SubChunk.SIZE);
        int cz = Math.floorDiv((int) Math.floor(centerZ), SubChunk.SIZE);
        int unloadDist = renderDistance + 4;

        for (Chunk chunk : chunkCache.values()) {
            int dx = chunk.chunkX() - cx;
            int dz = chunk.chunkZ() - cz;
            if (dx * dx + dz * dz > unloadDist * unloadDist) {
                toUnload.add(new ChunkPos(chunk.chunkX(), chunk.chunkZ()));
            }
        }
        return toUnload;
    }

    /**
     * Removes a chunk, severing neighbour back-references first so no live chunk
     * retains a dangling pointer to the freed one.
     *
     * @param chunkX chunk X.
     * @param chunkZ chunk Z.
     */
    public void removeChunk(int chunkX, int chunkZ) {
        Chunk chunk = chunkCache.remove(packChunkKey(chunkX, chunkZ));
        if (chunk == null) {
            return;
        }
        breakNeighborReferences(chunk);
        chunk.clear();
        totalChunks.decrementAndGet();
    }

    private void breakNeighborReferences(Chunk chunk) {
        int x = chunk.chunkX();
        int z = chunk.chunkZ();

        Chunk north = getChunk(x, z - 1);
        if (north != null) north.setNeighbor(Chunk.Direction.SOUTH, null);
        Chunk south = getChunk(x, z + 1);
        if (south != null) south.setNeighbor(Chunk.Direction.NORTH, null);
        Chunk east = getChunk(x + 1, z);
        if (east != null) east.setNeighbor(Chunk.Direction.WEST, null);
        Chunk west = getChunk(x - 1, z);
        if (west != null) west.setNeighbor(Chunk.Direction.EAST, null);
    }

    // ===============================================================
    // Neighbours
    // ===============================================================

    /**
     * Wires a chunk's four horizontal neighbour references and the reciprocal
     * back-references on those neighbours.
     *
     * @param chunk the chunk to link.
     */
    public void updateChunkNeighbors(Chunk chunk) {
        int x = chunk.chunkX();
        int z = chunk.chunkZ();

        chunk.setNeighbor(Chunk.Direction.NORTH, getChunk(x, z - 1));
        chunk.setNeighbor(Chunk.Direction.SOUTH, getChunk(x, z + 1));
        chunk.setNeighbor(Chunk.Direction.EAST, getChunk(x + 1, z));
        chunk.setNeighbor(Chunk.Direction.WEST, getChunk(x - 1, z));

        Chunk north = getChunk(x, z - 1);
        if (north != null) north.setNeighbor(Chunk.Direction.SOUTH, chunk);
        Chunk south = getChunk(x, z + 1);
        if (south != null) south.setNeighbor(Chunk.Direction.NORTH, chunk);
        Chunk east = getChunk(x + 1, z);
        if (east != null) east.setNeighbor(Chunk.Direction.WEST, chunk);
        Chunk west = getChunk(x - 1, z);
        if (west != null) west.setNeighbor(Chunk.Direction.EAST, chunk);
    }

    /**
     * Marks the 3×3 neighbourhood around a chunk for remesh, so a boundary
     * change is reflected in adjacent chunk meshes.
     *
     * @param chunkX chunk X.
     * @param chunkZ chunk Z.
     */
    public void markNeighborsForRemesh(int chunkX, int chunkZ) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Chunk neighbor = getChunk(chunkX + dx, chunkZ + dz);
                if (neighbor != null) {
                    neighbor.setNeedsRemesh(true);
                }
            }
        }
    }

    // ===============================================================
    // Accessors
    // ===============================================================

    public Collection<Chunk> allChunks() {
        return chunkCache.values();
    }

    public int renderDistance() {
        return renderDistance;
    }

    public void setRenderDistance(int distance) {
        this.renderDistance = Math.max(2, Math.min(64, distance));
        LOG.info("[ChunkManager] - Config - Render distance set to {} chunks", this.renderDistance);
    }

    public int totalChunks() {
        return totalChunks.get();
    }

    public float totalMemoryUsageMB() {
        long total = 0;
        for (Chunk c : chunkCache.values()) {
            total += c.memoryUsage();
        }
        return total / (1024.0f * 1024.0f);
    }

    public void clear() {
        for (Chunk chunk : chunkCache.values()) {
            chunk.clear();
        }
        chunkCache.clear();
        totalChunks.set(0);
        LOG.info("[ChunkManager] - Status - Cleared all chunks");
    }

    // ===============================================================
    // Key Packing
    // ===============================================================

    private static long packChunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }
}
