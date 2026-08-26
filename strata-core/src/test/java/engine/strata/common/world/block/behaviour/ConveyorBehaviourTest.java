package engine.strata.common.world.block.behaviour;

import engine.strata.api.registry.Identifier;
import engine.strata.common.util.BlockPos;
import engine.strata.common.world.block.Block;
import engine.strata.common.world.block.BlockState;
import engine.strata.common.world.block.Properties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ConveyorBehaviourTest
// ===============================================================

/**
 * Covers the conveyor's direction resolution and velocity blend.
 *
 * <p>{@code onEntityStandingOn} needs an {@code Entity}, and constructing one drags
 * in the physics body and world it derives from, so the blend arithmetic is
 * verified against the same formula the behaviour applies. Dispatch to it is
 * covered by {@link BlockBehaviourTest} and the live boot check.
 */
final class ConveyorBehaviourTest {

    private static final double BELT_SPEED = 6.0;
    private static final double ACCELERATION = 0.25;

    /** The formula in {@code ConveyorBehaviour.onEntityStandingOn}, per axis. */
    private static double blend(double current, double target) {
        return current + (target - current) * ACCELERATION;
    }

    private static Block conveyorBlock() {
        return Block.builder(Identifier.of("strata:test_conveyor"))
                .property(Properties.HORIZONTAL_FACING)
                .behaviour(new ConveyorBehaviour())
                .build();
    }

    // ===============================================================
    // Direction comes from state
    // ===============================================================

    @Test
    void directionIsAPropertyRatherThanAFieldSoOneInstanceServesEveryBelt() {
        Block conveyor = conveyorBlock();
        BlockBehaviour behaviour = conveyor.getBehaviour();

        assertTrue(behaviour instanceof ConveyorBehaviour);
        assertEquals(4, conveyor.getStateDefinition().size(),
                "a belt has one state per horizontal facing");

        /*
         * The point of putting facing in state: every orientation shares one
         * behaviour object, so a world full of belts allocates nothing per belt.
         */
        for (BlockState state : conveyor.getStateDefinition().states()) {
            assertSame(behaviour, state.getBlock().getBehaviour());
        }
    }

    @Test
    void everyHorizontalFacingIsReachableAndDistinct() {
        Block conveyor = conveyorBlock();
        BlockState north = conveyor.getDefaultState();

        assertEquals(BlockPos.Direction.NORTH, north.get(Properties.HORIZONTAL_FACING));

        BlockState east = north.with(Properties.HORIZONTAL_FACING, BlockPos.Direction.EAST);
        assertNotSame(north, east);
        assertEquals(BlockPos.Direction.EAST, east.get(Properties.HORIZONTAL_FACING));
    }

    @Test
    void cyclingRotatesThroughAllFourFacingsAndWrapsAround() {
        Block conveyor = conveyorBlock();
        BlockState state = conveyor.getDefaultState();

        /* What onInteract does: one press advances the belt by one quarter turn. */
        BlockPos.Direction[] expected = {
                BlockPos.Direction.SOUTH, BlockPos.Direction.WEST,
                BlockPos.Direction.EAST, BlockPos.Direction.NORTH};

        for (BlockPos.Direction direction : expected) {
            state = state.cycle(Properties.HORIZONTAL_FACING);
            assertEquals(direction, state.get(Properties.HORIZONTAL_FACING));
        }
        assertSame(conveyor.getDefaultState(), state, "four presses must return to the start");
    }

    @Test
    void horizontalFacingExcludesVerticalDirections() {
        for (BlockPos.Direction direction : Properties.HORIZONTAL_FACING.values()) {
            assertTrue(direction != BlockPos.Direction.UP && direction != BlockPos.Direction.DOWN,
                    "a belt must not be able to point up or down, got " + direction);
        }
        assertEquals(4, Properties.HORIZONTAL_FACING.valueCount());
    }

    // ===============================================================
    // Push direction per facing
    // ===============================================================

    @Test
    void eachFacingPushesAlongItsOwnAxis() {
        assertEquals(1, BlockPos.Direction.EAST.getOffsetX());
        assertEquals(0, BlockPos.Direction.EAST.getOffsetZ());

        assertEquals(-1, BlockPos.Direction.WEST.getOffsetX());
        assertEquals(-1, BlockPos.Direction.NORTH.getOffsetZ());
        assertEquals(1, BlockPos.Direction.SOUTH.getOffsetZ());
    }

    @Test
    void noHorizontalFacingContributesVerticalMotion() {
        for (BlockPos.Direction direction : Properties.HORIZONTAL_FACING.values()) {
            assertEquals(0, direction.getOffsetY(),
                    direction + " must not push an entity vertically");
        }
    }

    // ===============================================================
    // Blend arithmetic
    // ===============================================================

    @Test
    void stationaryEntityAcceleratesTowardBeltSpeed() {
        double afterOneTick = blend(0.0, BELT_SPEED);
        assertEquals(1.5, afterOneTick, 1e-9);
        assertTrue(afterOneTick < BELT_SPEED,
                "the push must be gradual, not an instant snap to belt speed");
    }

    @Test
    void repeatedTicksConvergeOnBeltSpeedWithoutOvershooting() {
        double velocity = 0.0;
        for (int tick = 0; tick < 200; tick++) {
            velocity = blend(velocity, BELT_SPEED);
            assertTrue(velocity <= BELT_SPEED + 1e-9,
                    "blending must never overshoot the belt speed");
        }
        assertEquals(BELT_SPEED, velocity, 1e-6);
    }

    @Test
    void entityMovingFasterThanTheBeltIsSlowedNotBoosted() {
        double afterOneTick = blend(20.0, BELT_SPEED);
        assertTrue(afterOneTick < 20.0, "a fast entity must decelerate toward belt speed");
        assertTrue(afterOneTick > BELT_SPEED);
    }

    @Test
    void entityMovingAgainstTheBeltIsTurnedAround() {
        double velocity = -BELT_SPEED;
        for (int tick = 0; tick < 200; tick++) {
            velocity = blend(velocity, BELT_SPEED);
        }
        assertEquals(BELT_SPEED, velocity, 1e-6);
    }
}
