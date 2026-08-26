package engine.helios.physics.voxel;

import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.math.AABB;
import engine.strata.common.world.World;
import engine.strata.common.world.block.Block;

import java.util.List;

// ===============================================================
// BlockShapeResolver
// ===============================================================

/**
 * Converts a world block position into the list of world-space collision
 * {@link AABB}s that the physics engine tests against.
 *
 * <p>This is the single integration point between the block-model pipeline
 * ({@link Block#getCollisionBoxes()}) and the physics engine. Every AABB in a
 * block's model is expressed in block-local space with coordinates in [0, 1].
 * This class translates each box into world space by adding the integer block
 * origin, producing the shapes the swept AABB solver needs without any extra
 * allocation or conversion layer.
 *
 * <p>For non-collidable blocks (flowers, signs) and for air (id&nbsp;0) the
 * resolver returns an empty list so the physics engine skips them with no
 * additional branching.
 */
public final class BlockShapeResolver {

    private BlockShapeResolver() {}

    // ═══════════════════════════════════════════════════════════════════════
    // Resolution
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Returns the world-space collision AABBs for the block at {@code pos}.
     *
     * <p>The returned list is the block's local AABB list with each box
     * translated by the block's integer world origin. The list is empty for
     * non-solid blocks (air, flowers, signs).
     *
     * @param pos   the block coordinate to resolve.
     * @param world the world to read block IDs from.
     * @return an immutable-backed list of world-space AABBs (may be empty).
     */
    public static List<AABB> resolve(BlockPos pos, World world) {
        short blockId = world.getBlockId(pos);
        if (blockId == 0) {
            return List.of();
        }

        Block block = BlockRegistry.getByNumericId(blockId);
        if (block == null || !block.isCollidable()) {
            return List.of();
        }

        List<AABB> localBoxes = block.getCollisionBoxes();
        if (localBoxes.isEmpty()) {
            return List.of();
        }

        /*
         * Offset every block-local AABB by the block's integer world origin.
         * A full-cube block has a single AABB (0,0,0)→(1,1,1); offsetting it
         * by (bx, by, bz) gives (bx,by,bz)→(bx+1,by+1,bz+1), which is the
         * exact world-space volume of that block.
         */
        int bx = pos.getX();
        int by = pos.getY();
        int bz = pos.getZ();

        AABB[] result = new AABB[localBoxes.size()];
        for (int i = 0; i < localBoxes.size(); i++) {
            result[i] = localBoxes.get(i).offset(bx, by, bz);
        }
        return List.of(result);
    }
}
