package engine.helios.physics.creation;

import engine.strata.common.util.BlockPos;
import engine.strata.common.util.math.AABB;
import engine.strata.common.world.block.Block;

import java.util.List;

// ===============================================================
// CreationBlock
// ===============================================================

/**
 * One block's physics contribution inside a {@link PhysicsCreation}.
 *
 * <p>Local positions are in the creation's integer block grid; the creation's
 * centre of mass and orientation transform them to world space each tick. The
 * pre-computed {@link #localShapes} are the block-model AABBs in block-local
 * space — the same list that {@link engine.helios.physics.voxel.BlockShapeResolver}
 * would produce for an equivalent static world block.
 *
 * <p>Mass defaults to one kilogram per block but can be overridden per block
 * type when {@link PhysicsCreation#rebuild()} is called.
 *
 * @param localPos    integer position in the creation's local block grid.
 * @param block       block type (drives visual material and physics mass).
 * @param localShapes per-AABB collision shapes in creation-local space
 *                    (each coordinate relative to the creation origin).
 * @param mass        mass of this block in arbitrary physics units.
 */
public record CreationBlock(
        BlockPos localPos,
        Block    block,
        List<AABB> localShapes,
        float mass
) {
    /** Default mass per block in physics units. */
    public static final float DEFAULT_MASS = 1.0f;
}
