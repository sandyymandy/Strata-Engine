package engine.helios.physics.voxel;

import engine.helios.physics.core.PhysicsConfig;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.math.AABB;
import engine.strata.common.world.World;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// BlockShapeCache
// ===============================================================

/**
 * A streaming cache of world-space collision {@link AABB}s for the solid blocks
 * surrounding all active physics bodies.
 *
 * <p><b>Why a cache?</b> The {@link BlockShapeResolver} performs a registry
 * lookup and list allocation for every block queried. The narrow-phase solver
 * may query the same block position dozens of times per tick (once per entity,
 * once per dynamic body). Caching the resolved lists amortises that cost across
 * the whole tick.
 *
 * <p><b>Lazy resolution.</b> Entries are resolved on the first query for a
 * given position, not proactively. This means the cache never holds more
 * entries than have actually been tested, keeping memory usage proportional
 * to real access patterns.
 *
 * <p><b>Invalidation.</b> Block edits call {@link #invalidateAt(BlockPos)},
 * which removes the cached entry so the next query re-resolves from the world.
 * There is no stale-data window: the invalidation is synchronous with the
 * block edit.
 *
 * <p><b>Eviction.</b> Each tick, {@link #evictOutOfWindow} removes entries
 * outside the current streaming window so the cache does not grow without
 * bound as the player travels. This is called after the world-window is
 * computed in Phase 1 of the step pipeline.
 *
 * <p><b>Thread safety.</b> In the current single-threaded Phase D
 * implementation, all reads and writes happen on the main tick thread. The
 * threading layer (Phase E) will partition bodies so each worker reads a
 * disjoint spatial region, making the HashMap partitioned and safe without
 * locking.
 */
public final class BlockShapeCache {

    // ═══════════════════════════════════════════════════════════════════════
    // State
    // ═══════════════════════════════════════════════════════════════════════

    private final World world;

    /**
     * BlockPos → resolved world-space AABBs. An entry with an empty list
     * means the block at that position was resolved and found to be non-solid
     * (air or non-collidable).
     */
    private final Map<BlockPos, List<AABB>> cache = new HashMap<>(2048);

    /**
     * The axis-aligned window bounds that define which blocks are "live".
     * Updated each tick by {@link #setWindow}.
     */
    private int winMinX, winMinY, winMinZ;
    private int winMaxX, winMaxY, winMaxZ;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    public BlockShapeCache(World world) {
        this.world = world;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Window management
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Updates the streaming window to the union of cubes of radius
     * {@link PhysicsConfig#CACHE_RADIUS_H} / {@link PhysicsConfig#CACHE_RADIUS_V}
     * around the given world centre. The window is intentionally slightly
     * larger than the narrow-phase query range so cached entries are available
     * before the body reaches their edge.
     *
     * @param centreX world X of the window centre.
     * @param centreY world Y of the window centre.
     * @param centreZ world Z of the window centre.
     */
    public void setWindow(double centreX, double centreY, double centreZ) {
        int rH = PhysicsConfig.CACHE_RADIUS_H;
        int rV = PhysicsConfig.CACHE_RADIUS_V;
        winMinX = (int) Math.floor(centreX) - rH;
        winMaxX = (int) Math.ceil(centreX)  + rH;
        winMinY = (int) Math.floor(centreY) - rV;
        winMaxY = (int) Math.ceil(centreY)  + rV;
        winMinZ = (int) Math.floor(centreZ) - rH;
        winMaxZ = (int) Math.ceil(centreZ)  + rH;
    }

    /**
     * Expands the window to also cover a second centre (e.g. a second entity).
     * The window becomes the union of both cubes.
     */
    public void expandWindow(double centreX, double centreY, double centreZ) {
        int rH = PhysicsConfig.CACHE_RADIUS_H;
        int rV = PhysicsConfig.CACHE_RADIUS_V;
        winMinX = Math.min(winMinX, (int) Math.floor(centreX) - rH);
        winMaxX = Math.max(winMaxX, (int) Math.ceil(centreX)  + rH);
        winMinY = Math.min(winMinY, (int) Math.floor(centreY) - rV);
        winMaxY = Math.max(winMaxY, (int) Math.ceil(centreY)  + rV);
        winMinZ = Math.min(winMinZ, (int) Math.floor(centreZ) - rH);
        winMaxZ = Math.max(winMaxZ, (int) Math.ceil(centreZ)  + rH);
    }

    /**
     * Removes cache entries whose block positions are outside the current
     * streaming window. Called once per tick after {@link #setWindow} is
     * finalised.
     */
    public void evictOutOfWindow() {
        cache.entrySet().removeIf(e -> {
            BlockPos p = e.getKey();
            return p.getX() < winMinX || p.getX() > winMaxX
                || p.getY() < winMinY || p.getY() > winMaxY
                || p.getZ() < winMinZ || p.getZ() > winMaxZ;
        });
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Query
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Returns all cached world-space collision AABBs that overlap the given
     * axis-aligned query region.
     *
     * <p>The query iterates only over the block positions within the region
     * (at most a small integer range per query), resolving each one on first
     * access. This keeps individual narrow-phase queries to micro-second order
     * even for complex terrain.
     *
     * @param minX minimum X of the query region in world space.
     * @param minY minimum Y.
     * @param minZ minimum Z.
     * @param maxX maximum X.
     * @param maxY maximum Y.
     * @param maxZ maximum Z.
     * @return all collision AABBs whose world-space extents overlap the region.
     */
    public List<AABB> getInRegion(double minX, double minY, double minZ,
                                  double maxX, double maxY, double maxZ) {
        int bx0 = (int) Math.floor(minX);
        int by0 = (int) Math.floor(minY);
        int bz0 = (int) Math.floor(minZ);
        int bx1 = (int) Math.floor(maxX);
        int by1 = (int) Math.floor(maxY);
        int bz1 = (int) Math.floor(maxZ);

        List<AABB> result = new ArrayList<>();
        for (int x = bx0; x <= bx1; x++) {
            for (int y = by0; y <= by1; y++) {
                for (int z = bz0; z <= bz1; z++) {
                    List<AABB> shapes = getOrResolve(x, y, z);
                    for (AABB shape : shapes) {
                        if (overlaps(shape, minX, minY, minZ, maxX, maxY, maxZ)) {
                            result.add(shape);
                        }
                    }
                }
            }
        }
        return result;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Invalidation
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Removes the cached entry for the given block position so that the next
     * query re-resolves fresh block data from the world. Call this whenever
     * {@link engine.strata.common.world.World#setBlock} modifies a block.
     *
     * @param pos the edited block position.
     */
    public void invalidateAt(BlockPos pos) {
        cache.remove(pos);
    }

    /** Clears the entire cache. */
    public void clear() {
        cache.clear();
    }

    /** @return number of cached block entries (for debug info). */
    public int cacheSize() {
        return cache.size();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Internal helpers
    // ═══════════════════════════════════════════════════════════════════════

    private List<AABB> getOrResolve(int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        return cache.computeIfAbsent(pos,
                p -> BlockShapeResolver.resolve(p, world));
    }

    private static boolean overlaps(AABB shape,
                                    double minX, double minY, double minZ,
                                    double maxX, double maxY, double maxZ) {
        return shape.getMax().getX() > minX && shape.getMin().getX() < maxX
            && shape.getMax().getY() > minY && shape.getMin().getY() < maxY
            && shape.getMax().getZ() > minZ && shape.getMin().getZ() < maxZ;
    }
}
