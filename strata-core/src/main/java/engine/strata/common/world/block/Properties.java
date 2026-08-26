package engine.strata.common.world.block;

import engine.strata.api.state.BooleanProperty;
import engine.strata.api.state.EnumProperty;
import engine.strata.api.state.IntProperty;
import engine.strata.common.util.BlockPos;

// ===============================================================
// Properties
// ===============================================================

/**
 * The shared block properties the engine and its addons draw on.
 *
 * <p>Properties are identity-compared, so a block must reference the exact constant
 * it was declared with. Declaring {@code facing} locally in two places would
 * produce two properties that look identical and are not interchangeable, and a
 * state lookup with the wrong one fails. Common properties therefore live here as
 * single constants rather than being spelled out per block.
 */
public final class Properties {

    private Properties() {}

    /**
     * The four horizontal directions &mdash; the facing of a stair, chest, conveyor
     * or anything else that cannot point up or down.
     *
     * <p>A subset of the full direction enum rather than a separate one, so the
     * vertical values are rejected by the property itself instead of by a runtime
     * check every consumer has to remember.
     */
    public static final EnumProperty<BlockPos.Direction> HORIZONTAL_FACING =
            EnumProperty.of("facing", BlockPos.Direction.class,
                    BlockPos.Direction.NORTH, BlockPos.Direction.SOUTH,
                    BlockPos.Direction.WEST, BlockPos.Direction.EAST);

    /** All six directions, for blocks that can also point up or down. */
    public static final EnumProperty<BlockPos.Direction> FACING =
            EnumProperty.of("facing", BlockPos.Direction.class);

    /** Which half of its voxel a block occupies: a slab, a stair, a door. */
    public static final EnumProperty<Half> HALF = EnumProperty.of("half", Half.class);

    /** Whether a door, chest, trapdoor or gate is open. */
    public static final BooleanProperty OPEN = BooleanProperty.of("open");

    /** Whether a block is receiving a signal. */
    public static final BooleanProperty POWERED = BooleanProperty.of("powered");

    /** Whether a lamp, furnace or torch is currently lit. */
    public static final BooleanProperty LIT = BooleanProperty.of("lit");

    /** Growth progress for crops and saplings, {@code 0} through {@code 7}. */
    public static final IntProperty STAGE = IntProperty.of("stage", 0, 7);

    /**
     * The half of a voxel a block sits in.
     *
     * <p>{@code BOTTOM} first so it is the default: an unmodified slab or stair
     * rests on the floor.
     */
    public enum Half {
        BOTTOM,
        TOP
    }
}
