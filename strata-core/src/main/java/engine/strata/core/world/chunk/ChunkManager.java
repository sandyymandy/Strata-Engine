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

    private int renderDistance = 16;

    private final ConcurrentHashMap<Long, Region> regions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Chunk> chunkCache = new ConcurrentHashMap<>();

    private final AtomicInteger totalChunks = new AtomicInteger(0);
    private final AtomicInteger totalRegions = new AtomicInteger(0);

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
        long key = packChunkKey(chunkX, chunkZ);
        return chunkCache.computeIfAbsent(key, k -> {
            Chunk chunk = new Chunk(chunkX, chunkZ);
            addChunkToRegion(chunk);
            totalChunks.incrementAndGet();
            return chunk;
        });
    }

    private synchronized void addChunkToRegion(Chunk chunk) {
        int regionX = Math.floorDiv(chunk.getChunkX(), Region.SIZE);
        int regionZ = Math.floorDiv(chunk.getChunkZ(), Region.SIZE);
        int regionY = 0;

        long regionKey = packRegionKey(regionX, regionY, regionZ);
        Region region = regions.computeIfAbsent(regionKey, k -> {
            Region r = new Region(regionX, regionY, regionZ);
            totalRegions.incrementAndGet();
            return r;
        });

        region.addChunk(chunk);
    }

    /**
     * Checks if a chunk at world coordinates is loaded and generated.
     */
    public boolean isChunkLoadedAtWorldPos(double worldX, double worldZ) {
        int chunkX = Math.floorDiv((int) Math.floor(worldX), SubChunk.SIZE);
        int chunkZ = Math.floorDiv((int) Math.floor(worldZ), SubChunk.SIZE);
        return isChunkLoaded(chunkX, chunkZ);
    }

    /**
     * Checks if a chunk is loaded and generated.
     */
    public boolean isChunkLoaded(int chunkX, int chunkZ) {
        Chunk chunk = getChunk(chunkX, chunkZ);
        return chunk != null && chunk.isGenerated();
    }

    /**
     * Gets the chunk containing the world position, or null if not loaded.
     */
    public Chunk getChunkAtWorldPos(double worldX, double worldZ) {
        int chunkX = Math.floorDiv((int) Math.floor(worldX), SubChunk.SIZE);
        int chunkZ = Math.floorDiv((int) Math.floor(worldZ), SubChunk.SIZE);
        return getChunk(chunkX, chunkZ);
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
    public List<ChunkPos> getChunksToLoad(double centerX, double centerZ) {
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
        if (!isChunkLoaded(x, z) && isWithinRadius(x, z, cx, cz)) {
            out.add(new ChunkPos(x, z));
        }
    }

    private boolean isWithinRadius(int chunkX, int chunkZ, int centerX, int centerZ) {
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
    public List<ChunkPos> getChunksToUnload(double centerX, double centerZ) {
        List<ChunkPos> toUnload = new ArrayList<>();
        int cx = Math.floorDiv((int) Math.floor(centerX), SubChunk.SIZE);
        int cz = Math.floorDiv((int) Math.floor(centerZ), SubChunk.SIZE);
        int unloadDist = renderDistance + 4;

        for (Chunk chunk : chunkCache.values()) {
            int dx = chunk.getChunkX() - cx;
            int dz = chunk.getChunkZ() - cz;
            if (dx * dx + dz * dz > unloadDist * unloadDist) {
                toUnload.add(new ChunkPos(chunk.getChunkX(), chunk.getChunkZ()));
            }
        }
        return toUnload;
    }

    /**
     * Collects the regions within the given distance of the camera for the render
     * thread's broad-phase cull.
     *
     * <p>Deliberately not {@code synchronized}: it is called every frame on the
     * render thread and must never block on the generation thread, which holds the
     * manager's monitor while creating chunks. The backing {@code regions} map is a
     * {@link ConcurrentHashMap}, so iterating its values here is safe and
     * weakly-consistent &mdash; a region added or removed during iteration simply
     * appears or disappears a frame later, which is invisible in practice.
     */
    public List<Region> getVisibleRegions(float camX, float camY, float camZ,
                                          float maxDistance) {
        List<Region> visible = new ArrayList<>();
        for (Region r : regions.values()) {
            if (r.isVisible(camX, camY, camZ, maxDistance)) visible.add(r);
        }
        return visible;
    }

    /**
     * Removes a chunk, severing neighbour back-references first so no live chunk
     * retains a dangling pointer to the freed one.
     *
     * @param chunkX chunk X.
     * @param chunkZ chunk Z.
     */
    public synchronized void removeChunk(int chunkX, int chunkZ) {
        long key = packChunkKey(chunkX, chunkZ);
        Chunk chunk = chunkCache.remove(key);
        if (chunk == null) return;

        // Sever neighbor back-references FIRST so neighboring chunks
        // don't hold a dangling pointer to this chunk after clear().
        breakNeighborReferences(chunk);

        int regionX = Math.floorDiv(chunkX, Region.SIZE);
        int regionZ = Math.floorDiv(chunkZ, Region.SIZE);
        long regionKey = packRegionKey(regionX, 0, regionZ);
        Region region = regions.get(regionKey);

        if (region != null) {
            region.removeChunk(chunkX, chunkZ);
            if (region.isEmpty()) {
                regions.remove(regionKey);
                totalRegions.decrementAndGet();
            }
        }

        chunk.clear();
        totalChunks.decrementAndGet();
    }

    /**
     * Removes this chunk from all four neighbours' reference slots so
     * the freed Chunk object can be garbage-collected.
     */
    private void breakNeighborReferences(Chunk chunk) {
        int x = chunk.getChunkX();
        int z = chunk.getChunkZ();

        Chunk north = getChunk(x, z - 1);
        if (north != null) north.setNeighbor(Chunk.ChunkDirection.SOUTH, null);

        Chunk south = getChunk(x, z + 1);
        if (south != null) south.setNeighbor(Chunk.ChunkDirection.NORTH, null);

        Chunk east = getChunk(x + 1, z);
        if (east != null) east.setNeighbor(Chunk.ChunkDirection.WEST, null);

        Chunk west = getChunk(x - 1, z);
        if (west != null) west.setNeighbor(Chunk.ChunkDirection.EAST, null);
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
        int x = chunk.getChunkX();
        int z = chunk.getChunkZ();

        chunk.setNeighbor(Chunk.ChunkDirection.NORTH, getChunk(x, z - 1));
        chunk.setNeighbor(Chunk.ChunkDirection.SOUTH, getChunk(x, z + 1));
        chunk.setNeighbor(Chunk.ChunkDirection.EAST, getChunk(x + 1, z));
        chunk.setNeighbor(Chunk.ChunkDirection.WEST, getChunk(x - 1, z));

        Chunk north = getChunk(x, z - 1);
        if (north != null) north.setNeighbor(Chunk.ChunkDirection.SOUTH, chunk);
        Chunk south = getChunk(x, z + 1);
        if (south != null) south.setNeighbor(Chunk.ChunkDirection.NORTH, chunk);
        Chunk east = getChunk(x + 1, z);
        if (east != null) east.setNeighbor(Chunk.ChunkDirection.WEST, chunk);
        Chunk west = getChunk(x - 1, z);
        if (west != null) west.setNeighbor(Chunk.ChunkDirection.EAST, chunk);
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

    public Collection<Chunk> getAllChunks() {
        return chunkCache.values();
    }

    public synchronized Collection<Region> getAllRegions() {
        return new ArrayList<>(regions.values());
    }

    public synchronized void clear() {
        for (Chunk chunk : chunkCache.values()) {
            chunk.clear();
        }
        chunkCache.clear();
        regions.clear();
        totalChunks.set(0);
        totalRegions.set(0);
        LOG.info("[ChunkManager] - Status - Cleared all chunks");
    }

    public int renderDistance() {
        return renderDistance;
    }

    public void setRenderDistance(int distance) {
        this.renderDistance = Math.max(2, Math.min(64, distance));
        LOG.info("[ChunkManager] - Config - Render distance set to {} chunks", this.renderDistance);
    }

    public int getTotalChunks() {
        return totalChunks.get();
    }

    public int getTotalRegions() {
        return totalRegions.get();
    }

    public float getTotalMemoryUsageMB() {
        long total = 0;
        for (Chunk c : chunkCache.values()) {
            total += c.getMemoryUsage();
        }
        return total / (1024.0f * 1024.0f);
    }

    // ===============================================================
    // Key Packing
    // ===============================================================

    private static long packChunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    private static long packRegionKey(int regionX, int regionY, int regionZ) {
        return ((long) regionX << 42) | ((long) regionY << 21) | (regionZ & 0x1FFFFFL);
    }
}
