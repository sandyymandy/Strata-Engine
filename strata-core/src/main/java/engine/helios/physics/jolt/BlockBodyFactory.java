package engine.helios.physics.jolt;

import com.github.stephengold.joltjni.BodyCreationSettings;
import com.github.stephengold.joltjni.BodyInterface;
import com.github.stephengold.joltjni.BoxShape;
import com.github.stephengold.joltjni.Quat;
import com.github.stephengold.joltjni.RVec3;
import com.github.stephengold.joltjni.Vec3;
import com.github.stephengold.joltjni.enumerate.EActivation;
import com.github.stephengold.joltjni.enumerate.EMotionType;
import engine.strata.core.registries.BlockRegistry;
import engine.strata.core.util.BlockPos;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.World;
import engine.strata.core.world.block.Block;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// ===============================================================
// BlockBodyFactory
// ===============================================================

/**
 * Streams the world's solid blocks into Jolt as static collision bodies,
 * keeping only the blocks near active entities resident at any moment.
 *
 * <p>A voxel world has far too many blocks to hand every one to the physics
 * engine. Instead this factory maintains a moving window of static bodies around
 * the entities that need collision. Each tick it is told which block-column
 * regions are "active" (near an entity); it creates one static body per solid,
 * collidable block inside those regions and destroys the bodies for blocks that
 * have fallen outside the window. Bodies are grouped by region so a whole region
 * can be added or removed in one pass, and so re-entering a region is cheap.
 *
 * <p>This mirrors the engine's virtual-streaming philosophy: nothing is
 * statically materialised for the entire world; collision geometry is realised
 * on demand around the simulation's focus and released when no longer needed.
 *
 * <p>Each block body carries the friction and restitution of its
 * {@link PhysicsMaterialType}, so an ice or honey block feels different the
 * instant a character stands on it &mdash; Jolt combines the block's friction
 * with the character's at every contact.
 */
public final class BlockBodyFactory {

    private static final Logger LOG = CoreLogger.get(BlockBodyFactory.class);

    /**
     * The edge length, in blocks, of a physics region. Blocks are batched into
     * cubic regions of this size so streaming works in coarse, cache-friendly
     * units rather than per block.
     */
    public static final int REGION_SIZE = 8;

    private final World world;
    private final PhysicsWorld physics;

    /*
     * Live regions: region key -> the Jolt body ids created for that region.
     * A region is present here exactly while its bodies are in the simulation.
     */
    private final Map<RegionKey, int[]> regionBodies = new HashMap<>();

    private int createdThisSync = 0;
    private int removedThisSync = 0;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * @param world   the world whose blocks are streamed into physics.
     * @param physics the physics world that owns the body interface.
     */
    public BlockBodyFactory(World world, PhysicsWorld physics) {
        this.world = world;
        this.physics = physics;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Streaming
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Reconciles the resident static bodies with the requested active regions:
     * builds bodies for newly active regions and destroys bodies for regions
     * that are no longer active. Idempotent &mdash; calling it with an unchanged
     * region set does nothing.
     *
     * @param activeRegions the regions that should currently have collision
     *                      bodies, typically the regions overlapping the
     *                      collision window around every entity.
     */
    public void sync(Set<RegionKey> activeRegions) {
        createdThisSync = 0;
        removedThisSync = 0;

        // Remove regions that are resident but no longer active.
        List<RegionKey> toRemove = new ArrayList<>();
        for (RegionKey key : regionBodies.keySet()) {
            if (!activeRegions.contains(key)) {
                toRemove.add(key);
            }
        }
        for (RegionKey key : toRemove) {
            destroyRegion(key);
        }

        /*
         * Build regions that are active but not yet resident. Skip any whose
         * terrain has not finished generating; they will be retried on a later
         * sync once the chunk is loaded, which fixes the spawn-time race where a
         * region built against not-yet-generated (all-air) terrain would stay
         * permanently empty and let the player clip through.
         */
        for (RegionKey key : activeRegions) {
            if (!regionBodies.containsKey(key) && isRegionColumnLoaded(key)) {
                buildRegion(key);
            }
        }

        if (createdThisSync > 0 || removedThisSync > 0) {
            LOG.debug("[BlockBodyFactory] - Sync - +{} bodies, -{} bodies ({} regions resident)",
                    createdThisSync, removedThisSync, regionBodies.size());
        }
    }

    /**
     * Computes the set of regions overlapping a cubic window of the given radius
     * (in blocks) centred on a world position. Callers union this across every
     * entity to form the argument to {@link #sync(Set)}.
     *
     * @param centerX      window centre world X.
     * @param centerY      window centre world Y.
     * @param centerZ      window centre world Z.
     * @param radiusBlocks half-extent of the window in blocks.
     * @return the overlapping region keys.
     */
    public static Set<RegionKey> regionsAround(double centerX, double centerY, double centerZ,
                                               int radiusBlocks) {
        Set<RegionKey> regions = new HashSet<>();
        int minRegX = Math.floorDiv((int) Math.floor(centerX - radiusBlocks), REGION_SIZE);
        int maxRegX = Math.floorDiv((int) Math.floor(centerX + radiusBlocks), REGION_SIZE);
        int minRegY = Math.floorDiv((int) Math.floor(centerY - radiusBlocks), REGION_SIZE);
        int maxRegY = Math.floorDiv((int) Math.floor(centerY + radiusBlocks), REGION_SIZE);
        int minRegZ = Math.floorDiv((int) Math.floor(centerZ - radiusBlocks), REGION_SIZE);
        int maxRegZ = Math.floorDiv((int) Math.floor(centerZ + radiusBlocks), REGION_SIZE);

        for (int rx = minRegX; rx <= maxRegX; rx++) {
            for (int ry = minRegY; ry <= maxRegY; ry++) {
                for (int rz = minRegZ; rz <= maxRegZ; rz++) {
                    regions.add(new RegionKey(rx, ry, rz));
                }
            }
        }
        return regions;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Region Build / Destroy
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Tests whether the chunk column(s) spanned by a region's horizontal
     * footprint have finished generating. A region only becomes resident once
     * its terrain exists, so bodies are never built against all-air placeholder
     * blocks.
     *
     * @param key the region to test.
     * @return {@code true} if every corner of the region's footprint sits in a
     *         loaded chunk.
     */
    private boolean isRegionColumnLoaded(RegionKey key) {
        int minX = key.x() * REGION_SIZE;
        int minZ = key.z() * REGION_SIZE;
        int maxX = minX + REGION_SIZE - 1;
        int maxZ = minZ + REGION_SIZE - 1;
        return world.isChunkLoaded(minX, minZ)
                && world.isChunkLoaded(maxX, minZ)
                && world.isChunkLoaded(minX, maxZ)
                && world.isChunkLoaded(maxX, maxZ);
    }

    /**
     * Creates a static, unit-cube body for every solid, collidable block in the
     * region and records their ids under the region key. Bodies use the block's
     * physics-material friction and restitution.
     */
    private void buildRegion(RegionKey key) {
        BodyInterface bodies = physics.bodyInterface();

        int baseX = key.x() * REGION_SIZE;
        int baseY = key.y() * REGION_SIZE;
        int baseZ = key.z() * REGION_SIZE;

        List<Integer> ids = new ArrayList<>();

        for (int lx = 0; lx < REGION_SIZE; lx++) {
            for (int ly = 0; ly < REGION_SIZE; ly++) {
                for (int lz = 0; lz < REGION_SIZE; lz++) {
                    int wx = baseX + lx;
                    int wy = baseY + ly;
                    int wz = baseZ + lz;

                    short blockId = world.getBlockId(new BlockPos(wx, wy, wz));
                    if (blockId == 0) {
                        continue;
                    }
                    Block block = BlockRegistry.getByNumericId(blockId);
                    if (block == null || !block.isCollidable()) {
                        continue;
                    }

                    int id = createBlockBody(bodies, wx, wy, wz, block.getPhysicsMaterial());
                    ids.add(id);
                }
            }
        }

        int[] idArray = new int[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            idArray[i] = ids.get(i);
        }
        regionBodies.put(key, idArray);
        createdThisSync += idArray.length;
    }

    /**
     * Creates one static unit-cube body centred on a block cell. A block cell
     * spans {@code [wx, wx+1)}, so the body sits at the cell centre with 0.5
     * half-extents.
     */
    private int createBlockBody(BodyInterface bodies, int wx, int wy, int wz,
                                PhysicsMaterialType material) {
        BoxShape shape = new BoxShape(new Vec3(0.5f, 0.5f, 0.5f));
        RVec3 center = new RVec3(wx + 0.5, wy + 0.5, wz + 0.5);

        BodyCreationSettings settings = new BodyCreationSettings(
                shape, center, Quat.sIdentity(),
                EMotionType.Static, PhysicsLayers.OBJECT_STATIC);
        settings.setFriction(material.friction());
        settings.setRestitution(material.restitution());

        int id = bodies.createAndAddBody(settings, EActivation.DontActivate);

        settings.close();
        shape.close();
        return id;
    }

    /**
     * Removes and destroys every body belonging to a region, then drops the
     * region from the resident set.
     */
    private void destroyRegion(RegionKey key) {
        int[] ids = regionBodies.remove(key);
        if (ids == null) {
            return;
        }
        BodyInterface bodies = physics.bodyInterface();
        for (int id : ids) {
            bodies.removeBody(id);
            bodies.destroyBody(id);
        }
        removedThisSync += ids.length;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Invalidation
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Marks the region containing a block as stale so its bodies are rebuilt on
     * the next {@link #sync(Set)}. Call after a block edit (place / break) so the
     * physical world tracks the change.
     *
     * @param pos the edited block position.
     */
    public void invalidateAt(BlockPos pos) {
        RegionKey key = new RegionKey(
                Math.floorDiv(pos.getX(), REGION_SIZE),
                Math.floorDiv(pos.getY(), REGION_SIZE),
                Math.floorDiv(pos.getZ(), REGION_SIZE));
        if (regionBodies.containsKey(key)) {
            destroyRegion(key);
            // It will be rebuilt next sync if still active.
        }
    }

    /** Removes all resident block bodies. Called on physics teardown. */
    public void clear() {
        List<RegionKey> keys = new ArrayList<>(regionBodies.keySet());
        for (RegionKey key : keys) {
            destroyRegion(key);
        }
        LOG.info("[BlockBodyFactory] - Clear - All block bodies removed");
    }

    /** @return the number of block-body regions currently resident. */
    public int residentRegionCount() {
        return regionBodies.size();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // RegionKey
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * An immutable key identifying a cubic {@link #REGION_SIZE}-block region by
     * its region-space coordinates.
     *
     * @param x region-space X (world X divided by {@link #REGION_SIZE}).
     * @param y region-space Y.
     * @param z region-space Z.
     */
    public record RegionKey(int x, int y, int z) {
    }
}
