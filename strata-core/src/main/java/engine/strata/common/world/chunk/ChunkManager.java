package engine.strata.common.world.chunk;

import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.block.BlockState;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

// ===============================================================
// ChunkManager
// ===============================================================

/**
 * Owns the loaded set of {@link Chunk Chunks} and decides what to load or unload
 * around a moving centre.
 *
 * <p>Chunks are cached in a {@link ConcurrentHashMap} keyed by a packed 64-bit 3D
 * coordinate, so lookup from the generation, meshing and render threads is
 * lock-free. Streaming is fully three-dimensional: loading scans a 3D box and keeps
 * what falls inside the render volume, and unloading uses a hysteresis buffer so
 * chunks near the edge do not thrash.
 *
 * <p>Horizontal and vertical render distances are separate, because worlds are far
 * wider than they are tall and streaming a full horizontal radius vertically would
 * be wasteful.
 *
 * <p>Most of the loaded volume above the terrain surface is empty air, so a chunk
 * that generates to nothing is not kept: its coordinate goes into {@link
 * #emptyChunks} at eight bytes instead of a heap object. That set also marks the
 * position as generated, so the streaming loop never re-requests it.
 */
public final class ChunkManager {

    private static final Logger LOG = CoreLogger.get(ChunkManager.class);

    /** Chunks per level-1 LOD section, the grid the aligned cube snaps to. */
    private static final int LOD_SECTION_STEP = 2;

    private int horizontalRenderDistance = 16;
    private int verticalRenderDistance = 8;

    /**
     * Makes the full-detail volume a Chebyshev cube instead of the default ellipsoid,
     * enabled while coarse LOD is active so it abuts the cubic LOD rings exactly. The
     * LOD start is kept even, so the cube's faces land on the level-1 section grid and
     * no ring section straddles the boundary — leaving neither the diagonal holes a
     * sphere-vs-cube mismatch produced nor the coplanar Z-fighting of an overlap.
     */
    private boolean lodAlignedFullDetail = false;

    private final ConcurrentHashMap<Long, Region> regions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Chunk> chunkCache = new ConcurrentHashMap<>();

    /**
     * Chunks that generated to pure air. The key alone records "generated, empty", so
     * the position is neither reloaded nor meshed.
     */
    private final Set<Long> emptyChunks = ConcurrentHashMap.newKeySet();

    /**
     * Chunks needing a remesh, delivered event-driven rather than by rescanning every
     * loaded chunk each tick. {@link #remeshQueued} deduplicates, so a chunk marked
     * several times before draining is enqueued once.
     */
    private final Queue<Long> remeshQueue = new ConcurrentLinkedQueue<>();
    private final Set<Long> remeshQueued = ConcurrentHashMap.newKeySet();

    /**
     * Positions newly found to be pure air.
     *
     * <p>Emptiness is a result, not an absence: it is the difference between "there is
     * nothing here" and "nothing has arrived yet", and a renderer needs it to know a
     * volume is complete rather than still filling. Only filled when someone is
     * listening, since a world generating its own terrain drains nothing.
     */
    private final Queue<Long> emptyQueue = new ConcurrentLinkedQueue<>();
    private volatile boolean trackEmpty = false;

    private final AtomicInteger totalChunks = new AtomicInteger(0);
    private final AtomicInteger totalRegions = new AtomicInteger(0);

    /**
     * Where edited chunks are read from and written to, or {@code null} when this world
     * is not persisted — tests and any transient world run with no storage at all.
     */
    private volatile ChunkStorage storage;

    // ===============================================================
    // Persistence
    // ===============================================================

    public void setStorage(ChunkStorage storage) {
        this.storage = storage;
    }

    public ChunkStorage getStorage() {
        return storage;
    }

    /**
     * Hands a chunk's contents to storage if it holds edits, and clears its dirty mark.
     *
     * <p>Callers hold this manager's monitor, and that is the point: {@link
     * #getOrCreateChunk} can recreate this coordinate the moment it is released, so a
     * save thread holding the {@link Chunk} itself could serialise a position that had
     * already been replaced. Copying now, in order, makes a recreated chunk's capture
     * land last.
     */
    private void saveIfDirty(Chunk chunk) {
        ChunkStorage target = storage;
        if (target == null || !chunk.isDirty()) {
            return;
        }
        target.save(chunk.capture());
        chunk.clearDirty();
    }

    // ===============================================================
    // Chunk access
    // ===============================================================

    public Chunk getChunk(int chunkX, int chunkY, int chunkZ) {
        return chunkCache.get(packChunkKey(chunkX, chunkY, chunkZ));
    }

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

    public boolean isChunkLoadedAtWorldPos(double worldX, double worldY, double worldZ) {
        int chunkX = Math.floorDiv((int) Math.floor(worldX), Chunk.SIZE);
        int chunkY = Math.floorDiv((int) Math.floor(worldY), Chunk.SIZE);
        int chunkZ = Math.floorDiv((int) Math.floor(worldZ), Chunk.SIZE);
        return isChunkLoaded(chunkX, chunkY, chunkZ);
    }

    /**
     * A position recorded as known-empty counts as loaded: it has been generated, it
     * simply holds no blocks, so the streaming loop must not request it again.
     */
    public boolean isChunkLoaded(int chunkX, int chunkY, int chunkZ) {
        if (emptyChunks.contains(packChunkKey(chunkX, chunkY, chunkZ))) {
            return true;
        }
        Chunk chunk = getChunk(chunkX, chunkY, chunkZ);
        return chunk != null && chunk.isGenerated();
    }

    public Chunk getChunkAtWorldPos(double worldX, double worldY, double worldZ) {
        int chunkX = Math.floorDiv((int) Math.floor(worldX), Chunk.SIZE);
        int chunkY = Math.floorDiv((int) Math.floor(worldY), Chunk.SIZE);
        int chunkZ = Math.floorDiv((int) Math.floor(worldZ), Chunk.SIZE);
        return getChunk(chunkX, chunkY, chunkZ);
    }

    // ===============================================================
    // Block access, in world coordinates
    // ===============================================================

    public short getBlock(int worldX, int worldY, int worldZ) {
        Chunk chunk = getChunk(
                Math.floorDiv(worldX, Chunk.SIZE),
                Math.floorDiv(worldY, Chunk.SIZE),
                Math.floorDiv(worldZ, Chunk.SIZE));
        return chunk == null ? 0 : chunk.getBlockWorld(worldX, worldY, worldZ);
    }

    public void setState(int worldX, int worldY, int worldZ, BlockState state) {
        int chunkX = Math.floorDiv(worldX, Chunk.SIZE);
        int chunkY = Math.floorDiv(worldY, Chunk.SIZE);
        int chunkZ = Math.floorDiv(worldZ, Chunk.SIZE);
        Chunk chunk = getOrCreateChunk(chunkX, chunkY, chunkZ);

        emptyChunks.remove(packChunkKey(chunkX, chunkY, chunkZ));
        if (!chunk.isGenerated()) {
            chunk.setGenerated(true);
        }

        chunk.setState(worldX - (chunkX * Chunk.SIZE),
                worldY - (chunkY * Chunk.SIZE),
                worldZ - (chunkZ * Chunk.SIZE), state);

        chunk.markDirty();

        enqueueRemesh(chunkX, chunkY, chunkZ);
        markNeighborsForRemesh(chunkX, chunkY, chunkZ);
    }

    /** @return the state there, or air's default when the chunk is not loaded. */
    public BlockState getState(int worldX, int worldY, int worldZ) {
        Chunk chunk = getChunk(Math.floorDiv(worldX, Chunk.SIZE),
                Math.floorDiv(worldY, Chunk.SIZE),
                Math.floorDiv(worldZ, Chunk.SIZE));
        if (chunk == null) {
            return BlockRegistry.AIR.getDefaultState();
        }
        return chunk.getState(worldX - (Math.floorDiv(worldX, Chunk.SIZE) * Chunk.SIZE),
                worldY - (Math.floorDiv(worldY, Chunk.SIZE) * Chunk.SIZE),
                worldZ - (Math.floorDiv(worldZ, Chunk.SIZE) * Chunk.SIZE));
    }

    public void setBlock(int worldX, int worldY, int worldZ, short blockId) {
        int chunkX = Math.floorDiv(worldX, Chunk.SIZE);
        int chunkY = Math.floorDiv(worldY, Chunk.SIZE);
        int chunkZ = Math.floorDiv(worldZ, Chunk.SIZE);
        Chunk chunk = getOrCreateChunk(chunkX, chunkY, chunkZ);

        /*
         * Editing into previously-air space authors real content. A pure-air chunk is
         * only a key, and one created on demand here starts un-generated - either way
         * the mesher skips it, so the edit would have collision but never render.
         */
        emptyChunks.remove(packChunkKey(chunkX, chunkY, chunkZ));
        if (!chunk.isGenerated()) {
            chunk.setGenerated(true);
        }

        chunk.setBlockWorld(worldX, worldY, worldZ, blockId);

        /*
         * A gameplay write, so this chunk no longer matches what the seed would produce
         * and must reach disk. Generation writes through Chunk.setBlock directly and
         * never gets here, which is why the mark lives on this funnel: an untouched
         * generated chunk stays clean and costs no bytes.
         */
        chunk.markDirty();

        enqueueRemesh(chunkX, chunkY, chunkZ);
        markNeighborsForRemesh(chunkX, chunkY, chunkZ);
    }

    // ===============================================================
    // Remesh scheduling
    // ===============================================================

    /** Idempotent: a chunk already pending is not enqueued again. */
    public void enqueueRemesh(int chunkX, int chunkY, int chunkZ) {
        long key = packChunkKey(chunkX, chunkY, chunkZ);
        if (remeshQueued.add(key)) {
            remeshQueue.offer(key);
        }
    }

    /** @return the next chunk to remesh, or {@code null}. Drained by the world each tick. */
    public ChunkPos pollRemesh() {
        Long key = remeshQueue.poll();
        if (key == null) {
            return null;
        }
        remeshQueued.remove(key);
        return new ChunkPos(unpackX(key), unpackY(key), unpackZ(key));
    }

    // ===============================================================
    // Load and unload planning
    // ===============================================================

    /**
     * The union of what every centre wants loaded, nearest-first.
     *
     * <p>Takes several centres because a world may hold several players and the
     * resident set is the union of their volumes. Sorted by distance to the
     * <em>nearest</em> centre, so each player's surroundings fill before anyone's
     * horizon.
     */
    public List<ChunkPos> getChunksToLoad(List<Vec3d> centres) {
        if (centres.isEmpty()) {
            return List.of();
        }
        Set<Long> seen = new HashSet<>();
        List<ChunkPos> chunks = new ArrayList<>();
        for (Vec3d centre : centres) {
            for (ChunkPos pos : getChunksToLoad(centre.getX(), centre.getY(), centre.getZ())) {
                if (seen.add(pos.packed())) {
                    chunks.add(pos);
                }
            }
        }
        chunks.sort(Comparator.comparingLong(pos -> nearestSquaredDistance(pos, centres)));
        return chunks;
    }

    private long nearestSquaredDistance(ChunkPos pos, List<Vec3d> centres) {
        long best = Long.MAX_VALUE;
        for (Vec3d centre : centres) {
            long d = squaredDistance(pos,
                    Math.floorDiv((int) Math.floor(centre.getX()), Chunk.SIZE),
                    Math.floorDiv((int) Math.floor(centre.getY()), Chunk.SIZE),
                    Math.floorDiv((int) Math.floor(centre.getZ()), Chunk.SIZE));
            best = Math.min(best, d);
        }
        return best;
    }

    /**
     * What no centre wants any more.
     *
     * <p>A chunk is unloaded only when it is outside <em>every</em> centre's buffer.
     * With two players that is the difference between streaming a shared world and each
     * unloading the other's ground out from under them.
     */
    public List<ChunkPos> getChunksToUnload(List<Vec3d> centres) {
        if (centres.isEmpty()) {
            return List.of();
        }
        List<ChunkPos> toUnload = new ArrayList<>();
        int h = horizontalRenderDistance + 4;
        int v = verticalRenderDistance + 4;

        for (Chunk chunk : chunkCache.values()) {
            if (outsideEveryBuffer(chunk.getChunkX(), chunk.getChunkY(), chunk.getChunkZ(),
                    centres, h, v)) {
                toUnload.add(new ChunkPos(
                        chunk.getChunkX(), chunk.getChunkY(), chunk.getChunkZ()));
            }
        }
        for (long key : emptyChunks) {
            if (outsideEveryBuffer(unpackX(key), unpackY(key), unpackZ(key), centres, h, v)) {
                toUnload.add(new ChunkPos(unpackX(key), unpackY(key), unpackZ(key)));
            }
        }
        return toUnload;
    }

    private boolean outsideEveryBuffer(int chunkX, int chunkY, int chunkZ,
                                       List<Vec3d> centres, int h, int v) {
        for (Vec3d centre : centres) {
            int cx = Math.floorDiv((int) Math.floor(centre.getX()), Chunk.SIZE);
            int cy = Math.floorDiv((int) Math.floor(centre.getY()), Chunk.SIZE);
            int cz = Math.floorDiv((int) Math.floor(centre.getZ()), Chunk.SIZE);
            if (!isOutsideBuffer(chunkX, chunkY, chunkZ, cx, cy, cz, h, v)) {
                return false;
            }
        }
        return true;
    }

    /** Positions inside the render volume that are not loaded, ordered nearest-first. */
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

    /** Chunks beyond the render volume plus a few of hysteresis on each axis. */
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

        /* Pruned on the same schedule so the key set does not grow without bound. */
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

    private boolean isOutsideBuffer(int chunkX, int chunkY, int chunkZ,
                                    int cx, int cy, int cz, int h, int v) {
        int dx = chunkX - cx;
        int dy = chunkY - cy;
        int dz = chunkZ - cz;
        if (lodAlignedFullDetail) {
            /*
             * One section of hysteresis between loading and unloading. Matching the load
             * boundary exactly is reasoning about what a client draws applied to what a
             * server keeps: with no slack, a player drifting one section discards a ring
             * and reloads it coming back, and flying up discards the ground within a
             * second - after which a joining player finds nothing near them and, since
             * nothing re-announces an existing chunk, is sent nothing at all.
             *
             * It cannot overlap the LOD ring: a chunk out in the slack belongs to a
             * section the renderer only draws once every chunk in it is renderable, and
             * it suppresses the coarse section in exactly that case.
             */
            return fullDetailSectionCheb(chunkX, chunkY, chunkZ, cx, cy, cz)
                    >= horizontalRenderDistance + LOD_SECTION_STEP;
        }
        double hn = (dx * dx + dz * dz) / (double) (h * h);
        double vn = (dy * dy) / (double) (v * v);
        return hn + vn > 1.0;
    }

    /**
     * A Chebyshev cube when coarse LOD is active, so the volume tiles against the cubic
     * rings; an ellipsoid otherwise, so both configured distances constrain it
     * independently.
     */
    private boolean isWithinRenderVolume(int chunkX, int chunkY, int chunkZ,
                                         int centerX, int centerY, int centerZ) {
        if (lodAlignedFullDetail) {
            return fullDetailSectionCheb(chunkX, chunkY, chunkZ, centerX, centerY, centerZ)
                    < horizontalRenderDistance;
        }
        int dx = chunkX - centerX;
        int dy = chunkY - centerY;
        int dz = chunkZ - centerZ;
        double h = horizontalRenderDistance;
        double v = verticalRenderDistance;
        double horizontal = (dx * dx + dz * dz) / (h * h);
        double vertical = (dy * dy) / (v * v);
        return horizontal + vertical <= 1.0;
    }

    /**
     * Chebyshev chunk distance from the player to the level-1 section containing this
     * chunk — the quantity the LOD manager thresholds when selecting ring sections.
     *
     * <p>Measuring the whole section on the absolute grid, rather than the chunk
     * relative to the player, is what makes the cube and the rings partition space: a
     * section is entirely full-detail below the start radius and entirely LOD at or
     * above it, whatever the player's parity within its own section.
     */
    private static int fullDetailSectionCheb(int chunkX, int chunkY, int chunkZ,
                                             int cx, int cy, int cz) {
        int step = LOD_SECTION_STEP;
        int nx = axisNearChunks(cx, Math.floorDiv(chunkX, step), step);
        int ny = axisNearChunks(cy, Math.floorDiv(chunkY, step), step);
        int nz = axisNearChunks(cz, Math.floorDiv(chunkZ, step), step);
        return Math.max(nx, Math.max(ny, nz));
    }

    /** Nearest chunk distance on one axis from the player to a section's chunk span. */
    private static int axisNearChunks(int playerChunk, int sectionCoord, int step) {
        int lo = sectionCoord * step;
        int hi = lo + step - 1;
        if (playerChunk < lo) {
            return lo - playerChunk;
        }
        if (playerChunk > hi) {
            return playerChunk - hi;
        }
        return 0;
    }

    private static long squaredDistance(ChunkPos pos, int cx, int cy, int cz) {
        long dx = pos.x() - cx;
        long dy = pos.y() - cy;
        long dz = pos.z() - cz;
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * Regions within range of the camera, for the render thread's broad-phase cull.
     *
     * <p>Deliberately not {@code synchronized}: it runs every frame on the render
     * thread and must never block on the generation thread, which holds this monitor
     * while creating chunks. Iterating the concurrent map is weakly consistent, so a
     * region added during iteration simply appears a frame later.
     */
    public List<Region> getVisibleRegions(float camX, float camY, float camZ,
                                          float maxDistance) {
        List<Region> visible = new ArrayList<>();
        for (Region r : regions.values()) {
            if (r.isVisible(camX, camY, camZ, maxDistance)) visible.add(r);
        }
        return visible;
    }

    public synchronized void removeChunk(int chunkX, int chunkY, int chunkZ) {
        long key = packChunkKey(chunkX, chunkY, chunkZ);

        /* Forget the empty marker, or revisiting is skipped as still-loaded. */
        emptyChunks.remove(key);

        Chunk chunk = chunkCache.remove(key);
        if (chunk == null) return;

        /* Capture while this monitor still excludes a concurrent unload of the position. */
        saveIfDirty(chunk);

        /* Sever back-references first, so no neighbour holds a dangling pointer. */
        breakNeighborReferences(chunk);
        detachRegion(chunkX, chunkY, chunkZ);

        chunk.release();
        totalChunks.decrementAndGet();
    }

    /**
     * Records a position as pure air, releasing the heap {@link Chunk} if generation
     * allocated one and keeping only the key.
     */
    public synchronized void markChunkEmpty(int chunkX, int chunkY, int chunkZ) {
        long key = packChunkKey(chunkX, chunkY, chunkZ);
        Chunk chunk = chunkCache.remove(key);
        if (chunk != null) {
            saveIfDirty(chunk);
            breakNeighborReferences(chunk);
            detachRegion(chunkX, chunkY, chunkZ);
            chunk.release();
            totalChunks.decrementAndGet();
        }
        emptyChunks.add(key);
        if (trackEmpty) {
            emptyQueue.offer(key);
        }
    }

    /**
     * Starts recording newly-empty positions for {@link #pollEmptyChunk()}. Off by
     * default: a world with nobody to tell would accumulate a queue nothing drains.
     */
    public void trackEmptyChunks() {
        this.trackEmpty = true;
    }

    public ChunkPos pollEmptyChunk() {
        Long key = emptyQueue.poll();
        return key == null ? null
                : new ChunkPos(ChunkPos.unpackX(key), ChunkPos.unpackY(key),
                        ChunkPos.unpackZ(key));
    }

    /** Callers hold this manager's monitor. Drops the region when it becomes empty. */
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

    /** Clears this chunk from all six neighbours so the freed object can be collected. */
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

    /** Wires a chunk's six neighbours and their reciprocal back-references. */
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
     * Marks the six face-adjacent neighbours for remesh.
     *
     * <p>Only the six, not the full 3&times;3&times;3 neighbourhood: a chunk's mesh
     * depends solely on the blocks across its six faces, so edge and corner neighbours
     * would re-mesh to an identical result. Marking all twenty-six inflated the
     * remesh load roughly fourfold during bulk generation, starving the mesh pipeline
     * and leaving holes while the queue drained.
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
        if (getChunk(chunkX, chunkY, chunkZ) != null) {
            enqueueRemesh(chunkX, chunkY, chunkZ);
        }
    }

    // ===============================================================
    // Accessors
    // ===============================================================

    public Collection<Chunk> getAllChunks() {
        return chunkCache.values();
    }

    /**
     * Whether a chunk belongs in the volume kept resident for somebody at the given
     * position.
     *
     * <p>The same predicate residency uses, exposed because the server has to decide
     * what to send a player and a second opinion about the volume's shape is a bug: it
     * is a section-snapped cube under coarse LOD and an ellipsoid otherwise, and a
     * sender guessing at a plain cube leaves the chunks between the two shapes loaded,
     * unsent, and permanently missing on the client.
     */
    public boolean isWithinRenderVolumeOf(int chunkX, int chunkY, int chunkZ,
                                          double centerX, double centerY, double centerZ) {
        return isWithinRenderVolume(chunkX, chunkY, chunkZ,
                Math.floorDiv((int) Math.floor(centerX), Chunk.SIZE),
                Math.floorDiv((int) Math.floor(centerY), Chunk.SIZE),
                Math.floorDiv((int) Math.floor(centerZ), Chunk.SIZE));
    }

    /**
     * @return how far, in chunks on any axis, a scan must reach to cover the render
     *         volume. <b>Not the same as the render distance.</b> Under coarse LOD the
     *         volume is snapped to the section grid and a section is resident when its
     *         <em>nearest</em> chunk is in range, so its far chunks sit a section
     *         further out — a scan bounded by the render distance misses that outer
     *         ring, and misses a different part of it depending where in a section the
     *         player stands.
     */
    public int fullDetailScanRadius() {
        return lodAlignedFullDetail
                ? horizontalRenderDistance + LOD_SECTION_STEP
                : Math.max(horizontalRenderDistance, verticalRenderDistance);
    }

    public boolean isEmptyChunk(int chunkX, int chunkY, int chunkZ) {
        return emptyChunks.contains(packChunkKey(chunkX, chunkY, chunkZ));
    }

    /**
     * @return the positions known to hold nothing but air. Needed by a player joining
     *         an already-generated world: emptiness is a fact the client must be told,
     *         and {@link #pollEmptyChunk()} only carries what was discovered since it
     *         was last drained.
     */
    public Set<Long> getEmptyChunkKeys() {
        return emptyChunks;
    }

    public synchronized Collection<Region> getAllRegions() {
        return new ArrayList<>(regions.values());
    }

    /**
     * Hands every resident chunk holding edits to storage without unloading any. The
     * world-save path: edits to chunks still inside the render distance are written
     * even though streaming never unloaded them.
     */
    public synchronized int saveAllDirty() {
        if (storage == null) {
            return 0;
        }
        int saved = 0;
        for (Chunk chunk : chunkCache.values()) {
            if (chunk.isDirty()) {
                saveIfDirty(chunk);
                saved++;
            }
        }
        if (saved > 0) {
            LOG.info("Handed {} edited chunks to storage", saved);
        }
        return saved;
    }

    public synchronized void clear() {
        /* Edits in resident chunks would otherwise be dropped on the floor. */
        saveAllDirty();
        for (Chunk chunk : chunkCache.values()) {
            chunk.release();
        }
        chunkCache.clear();
        regions.clear();
        emptyChunks.clear();
        remeshQueue.clear();
        remeshQueued.clear();
        totalChunks.set(0);
        totalRegions.set(0);
        LOG.info("Cleared all chunks");
    }

    public int horizontalRenderDistance() {
        return horizontalRenderDistance;
    }

    public int verticalRenderDistance() {
        return verticalRenderDistance;
    }

    public void setHorizontalRenderDistance(int distance) {
        this.horizontalRenderDistance = Math.max(2, Math.min(64, distance));
        LOG.info("Horizontal render distance set to {} chunks",
                this.horizontalRenderDistance);
    }

    public void setVerticalRenderDistance(int distance) {
        this.verticalRenderDistance = Math.max(1, Math.min(64, distance));
        LOG.info("Vertical render distance set to {} chunks",
                this.verticalRenderDistance);
    }

    /** Switches between the LOD-aligned cube and the default ellipsoid. */
    public void setLodAlignedFullDetail(boolean aligned) {
        this.lodAlignedFullDetail = aligned;
        LOG.info("Full-detail volume is now {}",
                aligned ? "an LOD-aligned cube" : "an ellipsoid");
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
    // Key packing
    // ===============================================================

    /** 21 bits per axis, matching {@link ChunkPos}. */
    private static long packChunkKey(int chunkX, int chunkY, int chunkZ) {
        return ChunkPos.pack(chunkX, chunkY, chunkZ);
    }

    private static long packRegionKey(int regionX, int regionY, int regionZ) {
        return ((regionX & 0x1FFFFFL) << 42)
                | ((regionY & 0x1FFFFFL) << 21)
                | (regionZ & 0x1FFFFFL);
    }

    private static int unpackX(long key) {
        return ChunkPos.unpackX(key);
    }

    private static int unpackY(long key) {
        return ChunkPos.unpackY(key);
    }

    private static int unpackZ(long key) {
        return ChunkPos.unpackZ(key);
    }
}
