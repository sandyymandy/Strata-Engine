package engine.strata.core.world.chunk;

import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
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
 * 3D chunk coordinate, so lookup from the generation, meshing, and render
 * threads is lock-free. Streaming now operates in three dimensions: a chunk is a
 * standalone cube, so loading scans a 3D bounding box around the centre and
 * keeps only the chunks inside a spherical (ellipsoidal) render volume, giving a
 * natural radiate-from-the-player fill order. Unloading drops chunks past the
 * render distance plus a hysteresis buffer so chunks near the edge do not
 * thrash.
 *
 * <p>Two render distances are configured independently: a
 * {@link #horizontalRenderDistance} applied to the X and Z axes and a
 * {@link #verticalRenderDistance} applied to Y, because worlds are typically far
 * wider than they are tall and streaming a full horizontal radius vertically
 * would be wasteful.
 *
 * <p>With true 3D streaming most of the loaded volume above the terrain surface
 * is empty air. Retaining a full {@link Chunk} object for every such position
 * would waste memory, so a chunk that generates to nothing but air is not kept:
 * its coordinate is recorded in the lightweight {@link #emptyChunks} key set
 * (eight bytes per entry) instead. That set both frees the heap object and marks
 * the position as already generated, so the streaming loop never re-requests it.
 * Empty keys are pruned alongside real chunks as they fall outside the unload
 * buffer.
 */
public final class ChunkManager {

    private static final Logger LOG = CoreLogger.get(ChunkManager.class);

    private int horizontalRenderDistance = 16;
    private int verticalRenderDistance = 8;

    private final ConcurrentHashMap<Long, Region> regions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Chunk> chunkCache = new ConcurrentHashMap<>();

    /**
     * Packed keys of chunks that generated to pure air. These carry no heap
     * {@link Chunk}; the key alone records "generated, empty" so the position is
     * neither reloaded nor meshed.
     */
    private final Set<Long> emptyChunks = ConcurrentHashMap.newKeySet();

    private final AtomicInteger totalChunks = new AtomicInteger(0);
    private final AtomicInteger totalRegions = new AtomicInteger(0);

    // ===============================================================
    // Chunk Access
    // ===============================================================

    public Chunk getChunk(int chunkX, int chunkY, int chunkZ) {
        return chunkCache.get(packChunkKey(chunkX, chunkY, chunkZ));
    }

    /**
     * Returns the chunk at the given coordinates, creating and caching an empty
     * one if absent.
     *
     * @param chunkX chunk X.
     * @param chunkY chunk Y.
     * @param chunkZ chunk Z.
     * @return the existing or newly created chunk.
     */
    public Chunk getOrCreateChunk(int chunkX, int chunkY, int chunkZ) {
        long key = packChunkKey(chunkX, chunkY, chunkZ);
        return chunkCache.computeIfAbsent(key, k -> {
            Chunk chunk = new Chunk(chunkX, chunkY, chunkZ);
            addChunkToRegion(chunk);
            totalChunks.incrementAndGet();
            return chunk;
        });
    }

    private synchronized void addChunkToRegion(Chunk chunk) {
        int regionX = Math.floorDiv(chunk.getChunkX(), Region.SIZE);
        int regionY = Math.floorDiv(chunk.getChunkY(), Region.SIZE);
        int regionZ = Math.floorDiv(chunk.getChunkZ(), Region.SIZE);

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
    public boolean isChunkLoadedAtWorldPos(double worldX, double worldY, double worldZ) {
        int chunkX = Math.floorDiv((int) Math.floor(worldX), Chunk.SIZE);
        int chunkY = Math.floorDiv((int) Math.floor(worldY), Chunk.SIZE);
        int chunkZ = Math.floorDiv((int) Math.floor(worldZ), Chunk.SIZE);
        return isChunkLoaded(chunkX, chunkY, chunkZ);
    }

    /**
     * Checks if a chunk is loaded and generated. A position recorded as a
     * known-empty air chunk counts as loaded: it has been generated, it simply
     * holds no blocks, so the streaming loop must not request it again.
     */
    public boolean isChunkLoaded(int chunkX, int chunkY, int chunkZ) {
        if (emptyChunks.contains(packChunkKey(chunkX, chunkY, chunkZ))) {
            return true;
        }
        Chunk chunk = getChunk(chunkX, chunkY, chunkZ);
        return chunk != null && chunk.isGenerated();
    }

    /**
     * Gets the chunk containing the world position, or null if not loaded.
     */
    public Chunk getChunkAtWorldPos(double worldX, double worldY, double worldZ) {
        int chunkX = Math.floorDiv((int) Math.floor(worldX), Chunk.SIZE);
        int chunkY = Math.floorDiv((int) Math.floor(worldY), Chunk.SIZE);
        int chunkZ = Math.floorDiv((int) Math.floor(worldZ), Chunk.SIZE);
        return getChunk(chunkX, chunkY, chunkZ);
    }

    // ===============================================================
    // Block Access (world coordinates)
    // ===============================================================

    public short getBlock(int worldX, int worldY, int worldZ) {
        Chunk chunk = getChunk(
                Math.floorDiv(worldX, Chunk.SIZE),
                Math.floorDiv(worldY, Chunk.SIZE),
                Math.floorDiv(worldZ, Chunk.SIZE));
        return chunk == null ? 0 : chunk.getBlockWorld(worldX, worldY, worldZ);
    }

    public void setBlock(int worldX, int worldY, int worldZ, short blockId) {
        Chunk chunk = getOrCreateChunk(
                Math.floorDiv(worldX, Chunk.SIZE),
                Math.floorDiv(worldY, Chunk.SIZE),
                Math.floorDiv(worldZ, Chunk.SIZE));
        chunk.setBlockWorld(worldX, worldY, worldZ, blockId);
    }

    // ===============================================================
    // Load / Unload Planning
    // ===============================================================

    /**
     * Computes the list of chunk positions to load around a world-space centre.
     *
     * <p>The scan walks a 3D bounding box sized by the horizontal and vertical
     * render distances, keeps only positions inside the spherical render volume
     * (an ellipsoid honouring both distances), skips already-loaded chunks, and
     * returns the survivors ordered nearest-first so terrain fills outward from
     * the player.
     *
     * @param centerX world-space X of the centre.
     * @param centerY world-space Y of the centre.
     * @param centerZ world-space Z of the centre.
     * @return the ordered load list.
     */
    public List<ChunkPos> getChunksToLoad(double centerX, double centerY, double centerZ) {
        List<ChunkPos> chunks = new ArrayList<>();
        int cx = Math.floorDiv((int) Math.floor(centerX), Chunk.SIZE);
        int cy = Math.floorDiv((int) Math.floor(centerY), Chunk.SIZE);
        int cz = Math.floorDiv((int) Math.floor(centerZ), Chunk.SIZE);

        int h = horizontalRenderDistance;
        int v = verticalRenderDistance;

        for (int y = cy - v; y <= cy + v; y++) {
            for (int z = cz - h; z <= cz + h; z++) {
                for (int x = cx - h; x <= cx + h; x++) {
                    if (isWithinRenderVolume(x, y, z, cx, cy, cz)
                            && !isChunkLoaded(x, y, z)) {
                        chunks.add(new ChunkPos(x, y, z));
                    }
                }
            }
        }

        chunks.sort(Comparator.comparingLong(p -> squaredDistance(p, cx, cy, cz)));
        return chunks;
    }

    /**
     * Computes chunks to unload: those beyond the render volume plus a
     * hysteresis buffer of a few chunks on each axis.
     *
     * @param centerX world-space X of the centre.
     * @param centerY world-space Y of the centre.
     * @param centerZ world-space Z of the centre.
     * @return the positions to unload.
     */
    public List<ChunkPos> getChunksToUnload(double centerX, double centerY, double centerZ) {
        List<ChunkPos> toUnload = new ArrayList<>();
        int cx = Math.floorDiv((int) Math.floor(centerX), Chunk.SIZE);
        int cy = Math.floorDiv((int) Math.floor(centerY), Chunk.SIZE);
        int cz = Math.floorDiv((int) Math.floor(centerZ), Chunk.SIZE);

        int h = horizontalRenderDistance + 4;
        int v = verticalRenderDistance + 4;

        for (Chunk chunk : chunkCache.values()) {
            if (isOutsideBuffer(chunk.getChunkX(), chunk.getChunkY(), chunk.getChunkZ(),
                    cx, cy, cz, h, v)) {
                toUnload.add(new ChunkPos(chunk.getChunkX(), chunk.getChunkY(), chunk.getChunkZ()));
            }
        }

        // Prune the lightweight empty-air keys on the same schedule so the set
        // does not grow without bound as the player explores. Removing them via
        // removeChunk simply drops the key.
        for (long key : emptyChunks) {
            int ex = unpackX(key);
            int ey = unpackY(key);
            int ez = unpackZ(key);
            if (isOutsideBuffer(ex, ey, ez, cx, cy, cz, h, v)) {
                toUnload.add(new ChunkPos(ex, ey, ez));
            }
        }
        return toUnload;
    }

    private static boolean isOutsideBuffer(int chunkX, int chunkY, int chunkZ,
                                           int cx, int cy, int cz, int h, int v) {
        int dx = chunkX - cx;
        int dy = chunkY - cy;
        int dz = chunkZ - cz;
        double hn = (dx * dx + dz * dz) / (double) (h * h);
        double vn = (dy * dy) / (double) (v * v);
        return hn + vn > 1.0;
    }

    /**
     * Spherical render-volume test: an ellipsoid whose horizontal radius is
     * {@link #horizontalRenderDistance} and whose vertical radius is
     * {@link #verticalRenderDistance}, so both configured distances constrain the
     * loaded set independently.
     */
    private boolean isWithinRenderVolume(int chunkX, int chunkY, int chunkZ,
                                         int centerX, int centerY, int centerZ) {
        int dx = chunkX - centerX;
        int dy = chunkY - centerY;
        int dz = chunkZ - centerZ;
        double h = horizontalRenderDistance;
        double v = verticalRenderDistance;
        double horizontal = (dx * dx + dz * dz) / (h * h);
        double vertical = (dy * dy) / (v * v);
        return horizontal + vertical <= 1.0;
    }

    private static long squaredDistance(ChunkPos pos, int cx, int cy, int cz) {
        long dx = pos.x() - cx;
        long dy = pos.y() - cy;
        long dz = pos.z() - cz;
        return dx * dx + dy * dy + dz * dz;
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
     * @param chunkY chunk Y.
     * @param chunkZ chunk Z.
     */
    public synchronized void removeChunk(int chunkX, int chunkY, int chunkZ) {
        long key = packChunkKey(chunkX, chunkY, chunkZ);

        // Forget any known-empty marker so revisiting this position later
        // regenerates it rather than being skipped as still-loaded.
        emptyChunks.remove(key);

        Chunk chunk = chunkCache.remove(key);
        if (chunk == null) return;

        // Sever neighbor back-references FIRST so neighboring chunks
        // don't hold a dangling pointer to this chunk after clear().
        breakNeighborReferences(chunk);
        detachRegion(chunkX, chunkY, chunkZ);

        chunk.clear();
        totalChunks.decrementAndGet();
    }

    /**
     * Records a chunk position as pure air: the heap {@link Chunk}, if one was
     * allocated during generation, is released and its coordinate is kept only as
     * a lightweight key. This is the memory-efficient path for the large volume
     * of empty sky and void that 3D streaming would otherwise fill with hollow
     * chunk objects.
     *
     * @param chunkX chunk X.
     * @param chunkY chunk Y.
     * @param chunkZ chunk Z.
     */
    public synchronized void markChunkEmpty(int chunkX, int chunkY, int chunkZ) {
        long key = packChunkKey(chunkX, chunkY, chunkZ);
        Chunk chunk = chunkCache.remove(key);
        if (chunk != null) {
            breakNeighborReferences(chunk);
            detachRegion(chunkX, chunkY, chunkZ);
            chunk.clear();
            totalChunks.decrementAndGet();
        }
        emptyChunks.add(key);
    }

    /**
     * Removes a chunk from its owning region, dropping the region when it becomes
     * empty. Callers hold this manager's monitor.
     */
    private void detachRegion(int chunkX, int chunkY, int chunkZ) {
        int regionX = Math.floorDiv(chunkX, Region.SIZE);
        int regionY = Math.floorDiv(chunkY, Region.SIZE);
        int regionZ = Math.floorDiv(chunkZ, Region.SIZE);
        long regionKey = packRegionKey(regionX, regionY, regionZ);
        Region region = regions.get(regionKey);

        if (region != null) {
            region.removeChunk(chunkX, chunkY, chunkZ);
            if (region.isEmpty()) {
                regions.remove(regionKey);
                totalRegions.decrementAndGet();
            }
        }
    }

    /**
     * Removes this chunk from all six neighbours' reference slots so the freed
     * Chunk object can be garbage-collected.
     */
    private void breakNeighborReferences(Chunk chunk) {
        int x = chunk.getChunkX();
        int y = chunk.getChunkY();
        int z = chunk.getChunkZ();

        Chunk north = getChunk(x, y, z - 1);
        if (north != null) north.setNeighbor(Chunk.ChunkDirection.SOUTH, null);

        Chunk south = getChunk(x, y, z + 1);
        if (south != null) south.setNeighbor(Chunk.ChunkDirection.NORTH, null);

        Chunk east = getChunk(x + 1, y, z);
        if (east != null) east.setNeighbor(Chunk.ChunkDirection.WEST, null);

        Chunk west = getChunk(x - 1, y, z);
        if (west != null) west.setNeighbor(Chunk.ChunkDirection.EAST, null);

        Chunk top = getChunk(x, y + 1, z);
        if (top != null) top.setNeighbor(Chunk.ChunkDirection.BOTTOM, null);

        Chunk bottom = getChunk(x, y - 1, z);
        if (bottom != null) bottom.setNeighbor(Chunk.ChunkDirection.TOP, null);
    }

    // ===============================================================
    // Neighbours
    // ===============================================================

    /**
     * Wires a chunk's six neighbour references and the reciprocal
     * back-references on those neighbours.
     *
     * @param chunk the chunk to link.
     */
    public void updateChunkNeighbors(Chunk chunk) {
        int x = chunk.getChunkX();
        int y = chunk.getChunkY();
        int z = chunk.getChunkZ();

        Chunk north = getChunk(x, y, z - 1);
        Chunk south = getChunk(x, y, z + 1);
        Chunk east = getChunk(x + 1, y, z);
        Chunk west = getChunk(x - 1, y, z);
        Chunk top = getChunk(x, y + 1, z);
        Chunk bottom = getChunk(x, y - 1, z);

        chunk.setNeighbor(Chunk.ChunkDirection.NORTH, north);
        chunk.setNeighbor(Chunk.ChunkDirection.SOUTH, south);
        chunk.setNeighbor(Chunk.ChunkDirection.EAST, east);
        chunk.setNeighbor(Chunk.ChunkDirection.WEST, west);
        chunk.setNeighbor(Chunk.ChunkDirection.TOP, top);
        chunk.setNeighbor(Chunk.ChunkDirection.BOTTOM, bottom);

        if (north != null) north.setNeighbor(Chunk.ChunkDirection.SOUTH, chunk);
        if (south != null) south.setNeighbor(Chunk.ChunkDirection.NORTH, chunk);
        if (east != null) east.setNeighbor(Chunk.ChunkDirection.WEST, chunk);
        if (west != null) west.setNeighbor(Chunk.ChunkDirection.EAST, chunk);
        if (top != null) top.setNeighbor(Chunk.ChunkDirection.BOTTOM, chunk);
        if (bottom != null) bottom.setNeighbor(Chunk.ChunkDirection.TOP, chunk);
    }

    /**
     * Marks the six <em>face-adjacent</em> neighbours of a chunk for remesh, so a
     * boundary change is reflected in the meshes that could see it.
     *
     * <p>Only the six face neighbours are marked, not the full {@code 3×3×3}
     * neighbourhood: a chunk's mesh depends solely on the blocks directly across
     * each of its six faces (that is all the boundary face-culling looks at), so
     * the twelve edge and eight corner neighbours share no faces with this chunk
     * and would re-mesh to an identical result. Marking all twenty-six was pure
     * wasted work &mdash; during bulk generation it inflated the remesh/upload
     * load roughly fourfold, which measurably starved the mesh pipeline and left
     * chunks unmeshed (holes) while the queue drained.
     *
     * @param chunkX chunk X.
     * @param chunkY chunk Y.
     * @param chunkZ chunk Z.
     */
    public void markNeighborsForRemesh(int chunkX, int chunkY, int chunkZ) {
        markForRemesh(chunkX - 1, chunkY, chunkZ);
        markForRemesh(chunkX + 1, chunkY, chunkZ);
        markForRemesh(chunkX, chunkY - 1, chunkZ);
        markForRemesh(chunkX, chunkY + 1, chunkZ);
        markForRemesh(chunkX, chunkY, chunkZ - 1);
        markForRemesh(chunkX, chunkY, chunkZ + 1);
    }

    private void markForRemesh(int chunkX, int chunkY, int chunkZ) {
        Chunk neighbor = getChunk(chunkX, chunkY, chunkZ);
        if (neighbor != null) {
            neighbor.setNeedsRemesh(true);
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
        emptyChunks.clear();
        totalChunks.set(0);
        totalRegions.set(0);
        LOG.info("[ChunkManager] - Status - Cleared all chunks");
    }

    public int horizontalRenderDistance() {
        return horizontalRenderDistance;
    }

    public int verticalRenderDistance() {
        return verticalRenderDistance;
    }

    public void setHorizontalRenderDistance(int distance) {
        this.horizontalRenderDistance = Math.max(2, Math.min(64, distance));
        LOG.info("[ChunkManager] - Config - Horizontal render distance set to {} chunks",
                this.horizontalRenderDistance);
    }

    public void setVerticalRenderDistance(int distance) {
        this.verticalRenderDistance = Math.max(1, Math.min(64, distance));
        LOG.info("[ChunkManager] - Config - Vertical render distance set to {} chunks",
                this.verticalRenderDistance);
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

    /**
     * Packs three chunk coordinates into a single 64-bit long for the lock-free
     * cache, allocating 21 bits per axis:
     * {@code ((x & 0x1FFFFF) << 42) | ((y & 0x1FFFFF) << 21) | (z & 0x1FFFFF)}.
     */
    private static long packChunkKey(int chunkX, int chunkY, int chunkZ) {
        return ((chunkX & 0x1FFFFFL) << 42)
                | ((chunkY & 0x1FFFFFL) << 21)
                | (chunkZ & 0x1FFFFFL);
    }

    private static long packRegionKey(int regionX, int regionY, int regionZ) {
        return ((regionX & 0x1FFFFFL) << 42)
                | ((regionY & 0x1FFFFFL) << 21)
                | (regionZ & 0x1FFFFFL);
    }

    private static int unpackX(long key) {
        return signExtend21((int) ((key >> 42) & 0x1FFFFFL));
    }

    private static int unpackY(long key) {
        return signExtend21((int) ((key >> 21) & 0x1FFFFFL));
    }

    private static int unpackZ(long key) {
        return signExtend21((int) (key & 0x1FFFFFL));
    }

    /** Sign-extends a 21-bit two's-complement field back to a full {@code int}. */
    private static int signExtend21(int value) {
        return (value & 0x100000) != 0 ? (value | ~0x1FFFFF) : value;
    }
}
