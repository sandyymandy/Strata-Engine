package engine.helios.physics.dynamic;

import engine.helios.physics.voxel.BlockShapeCache;
import engine.strata.core.item.Item;
import engine.strata.core.item.ItemStack;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.util.math.AABB;
import engine.strata.core.world.World;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// ===============================================================
// DynamicBodyManager
// ===============================================================

/**
 * Owns and steps all live {@link DynamicBody} instances each physics tick.
 *
 * <p>Create bodies via {@link #spawn} (generic userData) or
 * {@link #spawnItem} (convenience wrapper that attaches an {@link ItemStack}).
 * Remove them via {@link #despawn(UUID)} when collected, destroyed, or out of
 * range.
 *
 * <p>The manager steps each awake body every tick and handles block-cache
 * invalidation: when a block changes, bodies resting on or adjacent to that
 * position are woken so they fall/react correctly.
 */
public final class DynamicBodyManager {

    private static final Logger LOG = CoreLogger.get(DynamicBodyManager.class);

    /**
     * Default half-extents for a dropped-item body.
     * A compact 0.25 × 0.25 × 0.25 cube — small enough to fall into
     * one-block-wide gaps, big enough to rest on the top of a block.
     */
    public static final double ITEM_HALF_EXTENT = 0.125;

    private final Map<UUID, DynamicBody> bodies = new HashMap<>();
    private final World world;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    public DynamicBodyManager(World world) {
        this.world = world;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Spawning
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Spawns a dynamic body at the given centre-of-mass position with initial
     * velocity and attaches the provided userData.
     *
     * @param localShape  body-local AABB shape (used for half-extents only).
     * @param posX        world X of the body's centre of mass.
     * @param posY        world Y of the body's centre of mass.
     * @param posZ        world Z of the body's centre of mass.
     * @param velX        initial velocity X in blocks/s.
     * @param velY        initial velocity Y in blocks/s.
     * @param velZ        initial velocity Z in blocks/s.
     * @param userData    optional game-layer attachment (e.g. an {@link ItemStack}).
     * @return the new body.
     */
    public DynamicBody spawn(AABB localShape,
                             double posX, double posY, double posZ,
                             double velX, double velY, double velZ,
                             Object userData) {
        UUID id = UUID.randomUUID();
        double hw = localShape.getWidth()  * 0.5;
        double hh = localShape.getHeight() * 0.5;
        double hd = (localShape.getMax().getZ() - localShape.getMin().getZ()) * 0.5;

        DynamicBody body = new DynamicBody(id, posX, posY, posZ,
                                           velX, velY, velZ,
                                           hw, hh, hd, userData);
        bodies.put(id, body);
        LOG.debug("[DynamicBodyManager] - Spawn - Body {} at ({}, {}, {})", id, posX, posY, posZ);
        return body;
    }

    /**
     * Convenience overload that spawns a body to represent a dropped
     * {@link ItemStack} at the given block-feet position with a small random
     * scatter velocity.
     *
     * @param stack  the item stack this body represents.
     * @param x      world X of the spawn point.
     * @param y      world Y of the spawn point (top of the block the item drops from).
     * @param z      world Z of the spawn point.
     * @return the new body, carrying the stack as {@code userData}.
     */
    public DynamicBody spawnItem(ItemStack stack, double x, double y, double z) {
        AABB shape = new AABB(-ITEM_HALF_EXTENT, -ITEM_HALF_EXTENT, -ITEM_HALF_EXTENT,
                               ITEM_HALF_EXTENT,  ITEM_HALF_EXTENT,  ITEM_HALF_EXTENT);
        return spawn(shape, x, y + ITEM_HALF_EXTENT + 0.01, z,
                     0.0, 0.2, 0.0, stack);
    }

    /**
     * Removes and destroys the body with the given id.
     *
     * @param id the UUID of the body to remove.
     * @return {@code true} if a body with that id existed and was removed.
     */
    public boolean despawn(UUID id) {
        return bodies.remove(id) != null;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Step
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Advances all live dynamic bodies by one physics tick.
     * Sleeping bodies are skipped; held bodies skip their own integration
     * (the manipulator drives them instead).
     *
     * @param cache block shape cache (read-only during this call).
     */
    public void step(BlockShapeCache cache) {
        for (DynamicBody body : bodies.values()) {
            body.step(cache, world);
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Block invalidation
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Wakes any sleeping body whose AABB overlaps a region near the edited
     * block, so items resting on or beside the changed block react correctly.
     *
     * @param blockX world X of the edited block.
     * @param blockY world Y of the edited block.
     * @param blockZ world Z of the edited block.
     */
    public void wakeNear(int blockX, int blockY, int blockZ) {
        /*
         * A body resting directly on top of the changed block sits exactly
         * halfH + 1.0 blocks above it (its bottom flush with the block's top
         * face), which lands precisely on the boundary of a strict "<" test.
         * WAKE_MARGIN pushes the threshold past that boundary so a supporting
         * block broken out from underneath a sleeping body reliably wakes it
         * instead of leaving the body floating in place.
         */
        final double WAKE_MARGIN = 0.1;
        for (DynamicBody body : bodies.values()) {
            if (!body.isSleeping()) continue;
            if (Math.abs(body.getPosition().getX() - blockX) < body.halfW + 1.0 + WAKE_MARGIN
             && Math.abs(body.getPosition().getY() - blockY) < body.halfH + 1.0 + WAKE_MARGIN
             && Math.abs(body.getPosition().getZ() - blockZ) < body.halfD + 1.0 + WAKE_MARGIN) {
                body.sleepTracker.wake();
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Accessors
    // ═══════════════════════════════════════════════════════════════════════

    /** @return the body with the given id, or {@code null} if not found. */
    public DynamicBody getById(UUID id) {
        return bodies.get(id);
    }

    /** @return an unmodifiable view of all live bodies. */
    public Collection<DynamicBody> getAll() {
        return Collections.unmodifiableCollection(bodies.values());
    }

    /**
     * Returns all bodies whose centre of mass is within an axis-aligned region.
     * Useful for item collection detection.
     */
    public List<DynamicBody> getInRegion(double minX, double minY, double minZ,
                                          double maxX, double maxY, double maxZ) {
        List<DynamicBody> result = new ArrayList<>();
        for (DynamicBody body : bodies.values()) {
            if (body.getPosition().getX() >= minX && body.getPosition().getX() <= maxX
             && body.getPosition().getY() >= minY && body.getPosition().getY() <= maxY
             && body.getPosition().getZ() >= minZ && body.getPosition().getZ() <= maxZ) {
                result.add(body);
            }
        }
        return result;
    }

    /** @return the total number of live bodies (awake + sleeping). */
    public int size() {
        return bodies.size();
    }

    public void clear() {
        bodies.clear();
    }
}
