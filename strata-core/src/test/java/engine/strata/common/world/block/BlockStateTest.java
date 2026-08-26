package engine.strata.common.world.block;

import engine.strata.api.registry.Identifier;
import engine.strata.api.state.BooleanProperty;
import engine.strata.api.state.EnumProperty;
import engine.strata.api.state.IntProperty;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// BlockStateTest
// ===============================================================

/**
 * Covers state enumeration and the {@code with}/{@code cycle} transition table.
 *
 * <p>The transition table is precomputed index arithmetic, so it is exactly the
 * kind of code where an off-by-one produces a state that looks plausible but has
 * the wrong property value. These tests check transitions exhaustively rather than
 * by sampling.
 */
final class BlockStateTest {

    private enum Direction { DOWN, UP, NORTH, SOUTH, WEST, EAST }

    private enum Half { BOTTOM, TOP }

    private static final EnumProperty<Direction> FACING =
            EnumProperty.of("facing", Direction.class,
                    Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST);
    private static final EnumProperty<Half> HALF = EnumProperty.of("half", Half.class);
    private static final BooleanProperty OPEN = BooleanProperty.of("open");
    private static final IntProperty STAGE = IntProperty.of("stage", 0, 7);

    private static Block.Builder block(String path) {
        return Block.builder(Identifier.of(Identifier.ENGINE_NAMESPACE, path));
    }

    // ===============================================================
    // Enumeration
    // ===============================================================

    @Test
    void propertylessBlockStillHasExactlyOneState() {
        Block stone = block("stone").fullBlock().build();

        assertEquals(1, stone.getStateDefinition().size(),
                "a stateless block must still have one state so nothing downstream "
                        + "needs a special case for it");
        assertTrue(stone.getProperties().isEmpty());
        assertTrue(stone.getDefaultState().isDefault());
        assertSame(stone, stone.getDefaultState().getBlock());
    }

    @Test
    void stateCountIsTheProductOfValueCounts() {
        assertEquals(4, block("a").property(FACING).build().getStateDefinition().size());
        assertEquals(8, block("b").property(FACING).property(HALF).build()
                .getStateDefinition().size());
        assertEquals(16, block("c").property(FACING).property(HALF).property(OPEN).build()
                .getStateDefinition().size());
        assertEquals(8, block("d").property(STAGE).build().getStateDefinition().size());
    }

    @Test
    void defaultStateTakesEveryPropertysFirstValue() {
        Block door = block("door").property(FACING).property(HALF).property(OPEN).build();
        BlockState def = door.getDefaultState();

        assertEquals(Direction.NORTH, def.get(FACING));
        assertEquals(Half.BOTTOM, def.get(HALF));
        assertEquals(false, def.get(OPEN));
        assertEquals(0, def.getLocalIndex());
    }

    @Test
    void everyStateIsDistinctAndCoversEveryCombination() {
        Block door = block("door").property(FACING).property(HALF).property(OPEN).build();
        List<BlockState> states = door.getStateDefinition().states();

        Set<String> combinations = new HashSet<>();
        for (BlockState state : states) {
            combinations.add(state.get(FACING) + "|" + state.get(HALF) + "|" + state.get(OPEN));
        }
        assertEquals(16, combinations.size(), "every combination must appear exactly once");
    }

    @Test
    void localIndicesAreContiguousFromZero() {
        Block door = block("door").property(FACING).property(HALF).build();
        List<BlockState> states = door.getStateDefinition().states();

        for (int i = 0; i < states.size(); i++) {
            assertEquals(i, states.get(i).getLocalIndex());
            assertSame(states.get(i), door.getStateDefinition().byIndex(i));
        }
    }

    @Test
    void lastDeclaredPropertyVariesFastest() {
        Block door = block("door").property(FACING).property(HALF).build();
        List<BlockState> states = door.getStateDefinition().states();

        /* index 0 and 1 differ only in HALF, the last declared property. */
        assertEquals(states.get(0).get(FACING), states.get(1).get(FACING));
        assertNotSame(states.get(0).get(HALF), states.get(1).get(HALF));

        /* index 0 and 2 step FACING, having wrapped HALF. */
        assertNotSame(states.get(0).get(FACING), states.get(2).get(FACING));
        assertEquals(states.get(0).get(HALF), states.get(2).get(HALF));
    }

    // ===============================================================
    // Transitions
    // ===============================================================

    @Test
    void withResolvesToAnAlreadyEnumeratedSiblingNotACopy() {
        Block door = block("door").property(FACING).property(OPEN).build();
        BlockState closed = door.getDefaultState();
        BlockState opened = closed.with(OPEN, true);

        assertTrue(door.getStateDefinition().states().contains(opened),
                "with() must return a shared enumerated state, never a fresh object");
        assertEquals(true, opened.get(OPEN));
        assertEquals(closed.get(FACING), opened.get(FACING), "other properties must be preserved");
    }

    @Test
    void withReturnsTheSameInstanceWhenTheValueIsUnchanged() {
        Block door = block("door").property(FACING).property(OPEN).build();
        BlockState state = door.getDefaultState();
        assertSame(state, state.with(OPEN, false));
    }

    @Test
    void withIsExhaustivelyCorrectAcrossEveryStateAndValue() {
        Block door = block("door").property(FACING).property(HALF).property(OPEN).build();

        for (BlockState state : door.getStateDefinition().states()) {
            for (Direction facing : FACING.values()) {
                BlockState moved = state.with(FACING, facing);
                assertEquals(facing, moved.get(FACING));
                assertEquals(state.get(HALF), moved.get(HALF));
                assertEquals(state.get(OPEN), moved.get(OPEN));
            }
            for (Half half : HALF.values()) {
                BlockState moved = state.with(HALF, half);
                assertEquals(half, moved.get(HALF));
                assertEquals(state.get(FACING), moved.get(FACING));
                assertEquals(state.get(OPEN), moved.get(OPEN));
            }
            for (Boolean open : OPEN.values()) {
                BlockState moved = state.with(OPEN, open);
                assertEquals(open, moved.get(OPEN));
                assertEquals(state.get(FACING), moved.get(FACING));
                assertEquals(state.get(HALF), moved.get(HALF));
            }
        }
    }

    @Test
    void withRoundTripsBackToTheOriginalState() {
        Block door = block("door").property(FACING).property(STAGE).build();
        for (BlockState state : door.getStateDefinition().states()) {
            BlockState there = state.with(FACING, Direction.EAST).with(STAGE, 7);
            BlockState back = there.with(FACING, state.get(FACING)).with(STAGE, state.get(STAGE));
            assertSame(state, back);
        }
    }

    @Test
    void cycleAdvancesAndWrapsAround() {
        Block post = block("post").property(FACING).build();
        BlockState north = post.getDefaultState();

        BlockState south = north.cycle(FACING);
        assertEquals(Direction.SOUTH, south.get(FACING));

        BlockState wrapped = south.cycle(FACING).cycle(FACING).cycle(FACING);
        assertSame(north, wrapped, "cycling through every value must return to the start");
    }

    // ===============================================================
    // Failure modes
    // ===============================================================

    @Test
    void readingAnUndeclaredPropertyFails() {
        Block stone = block("stone").build();
        IllegalArgumentException thrown =
                assertThrows(IllegalArgumentException.class, () -> stone.getDefaultState().get(OPEN));
        assertTrue(thrown.getMessage().contains("open"), thrown.getMessage());
    }

    @Test
    void writingAnUndeclaredPropertyFails() {
        Block stone = block("stone").build();
        assertThrows(IllegalArgumentException.class,
                () -> stone.getDefaultState().with(OPEN, true));
    }

    @Test
    void writingAnIllegalValueFails() {
        Block post = block("post").property(FACING).build();
        assertThrows(IllegalArgumentException.class,
                () -> post.getDefaultState().with(FACING, Direction.UP),
                "FACING is restricted to horizontals; UP must be rejected");
    }

    @Test
    void hasReportsDeclaredPropertiesOnly() {
        BlockState state = block("post").property(FACING).build().getDefaultState();
        assertTrue(state.has(FACING));
        assertFalse(state.has(OPEN));
    }

    @Test
    void duplicatePropertyDeclarationIsRejected() {
        assertThrows(IllegalStateException.class,
                () -> block("bad").property(FACING).property(FACING).build());
    }

    @Test
    void twoDistinctPropertiesSharingANameAreRejected() {
        BooleanProperty other = BooleanProperty.of("open");
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> block("bad").property(OPEN).property(other).build());
        assertTrue(thrown.getMessage().contains("ambiguous"), thrown.getMessage());
    }

    @Test
    void nullPropertyIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> block("bad").property(null));
    }

    // ===============================================================
    // Presentation
    // ===============================================================

    @Test
    void toStringOmitsBracketsWhenThereAreNoProperties() {
        assertEquals("strata:stone", block("stone").build().getDefaultState().toString());
    }

    @Test
    void toStringListsPropertiesInDeclarationOrder() {
        Block door = block("door").property(FACING).property(HALF).build();
        assertEquals("strata:door[facing=north,half=bottom]",
                door.getDefaultState().toString());
    }
}
