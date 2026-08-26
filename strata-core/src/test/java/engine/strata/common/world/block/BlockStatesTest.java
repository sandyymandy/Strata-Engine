package engine.strata.common.world.block;

import engine.strata.api.registry.Identifier;
import engine.strata.api.state.BooleanProperty;
import engine.strata.api.state.EnumProperty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// BlockStatesTest
// ===============================================================

/**
 * Covers the global state-id table &mdash; the id space chunk storage, save files,
 * and the network protocol all address states through.
 *
 * <p>Contiguity and determinism are the properties that matter: a gap would waste
 * palette bits, and a non-reproducible assignment would mean a world saved by one
 * run is misread by the next.
 */
final class BlockStatesTest {

    private enum Direction { NORTH, SOUTH, WEST, EAST }

    private static final EnumProperty<Direction> FACING =
            EnumProperty.of("facing", Direction.class);
    private static final BooleanProperty OPEN = BooleanProperty.of("open");

    private static Block block(String path) {
        return Block.builder(Identifier.of(Identifier.ENGINE_NAMESPACE, path)).build();
    }

    @BeforeEach
    @AfterEach
    void resetTable() {
        BlockStates.resetForTesting();
    }

    // ===============================================================
    // Assignment
    // ===============================================================

    @Test
    void idsAreContiguousAndCoverEveryState() {
        Block air = block("air");
        Block door = Block.builder(Identifier.of("strata:door"))
                .property(FACING).property(OPEN).build();
        Block stone = block("stone");

        BlockStates.build(List.of(air, door, stone));

        assertEquals(1 + 8 + 1, BlockStates.count());
        for (int id = 0; id < BlockStates.count(); id++) {
            BlockState state = BlockStates.byGlobalId(id);
            assertEquals(id, state.getGlobalId(), "id " + id + " must round-trip");
        }
    }

    @Test
    void idsFollowBlockOrderThenLocalStateOrder() {
        Block first = block("first");
        Block door = Block.builder(Identifier.of("strata:door")).property(OPEN).build();

        BlockStates.build(List.of(first, door));

        assertEquals(0, first.getDefaultState().getGlobalId());
        assertEquals(1, door.getStateDefinition().byIndex(0).getGlobalId());
        assertEquals(2, door.getStateDefinition().byIndex(1).getGlobalId());
    }

    @Test
    void buildIsReproducibleForTheSameDeclarations() {
        Block a1 = block("a");
        Block b1 = Block.builder(Identifier.of("strata:b")).property(FACING).build();
        BlockStates.build(List.of(a1, b1));
        List<Integer> firstRun = BlockStates.all().stream().map(BlockState::getGlobalId).toList();

        BlockStates.resetForTesting();

        Block a2 = block("a");
        Block b2 = Block.builder(Identifier.of("strata:b")).property(FACING).build();
        BlockStates.build(List.of(a2, b2));
        List<Integer> secondRun = BlockStates.all().stream().map(BlockState::getGlobalId).toList();

        assertEquals(firstRun, secondRun);
    }

    @Test
    void isBuiltFlipsOnlyAfterBuilding() {
        assertFalse(BlockStates.isBuilt());
        BlockStates.build(List.of(block("stone")));
        assertTrue(BlockStates.isBuilt());
    }

    @Test
    void buildingTwiceIsRejected() {
        BlockStates.build(List.of(block("stone")));
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> BlockStates.build(List.of(block("dirt"))));
        assertTrue(thrown.getMessage().contains("already built"), thrown.getMessage());
    }

    @Test
    void assigningAnIdTwiceToOneStateIsRejected() {
        Block stone = block("stone");
        BlockStates.build(List.of(stone));
        assertThrows(IllegalStateException.class,
                () -> stone.getDefaultState().assignGlobalId(99),
                "reassigning would repoint every voxel already storing the old id");
    }

    // ===============================================================
    // Lookup
    // ===============================================================

    @Test
    void lookupResolvesTheSharedStateInstance() {
        Block door = Block.builder(Identifier.of("strata:door")).property(OPEN).build();
        BlockStates.build(List.of(door));

        BlockState open = door.getDefaultState().with(OPEN, true);
        assertSame(open, BlockStates.byGlobalId(open.getGlobalId()));
    }

    @Test
    void outOfRangeIdsReturnNullRatherThanThrowing() {
        BlockStates.build(List.of(block("stone")));

        assertNull(BlockStates.byGlobalId(-1));
        assertNull(BlockStates.byGlobalId(BlockStates.count()),
                "ids arrive from save files and packets, so an invalid one must be reportable "
                        + "rather than an exception deep in a decode loop");
        assertNull(BlockStates.byGlobalId(Integer.MAX_VALUE));
    }

    // ===============================================================
    // Palette sizing
    // ===============================================================

    @Test
    void bitsPerStateIsTheCeilingOfLogTwo() {
        BlockStates.build(List.of(block("only")));
        assertEquals(1, BlockStates.bitsPerState(), "a single state still needs one bit");
    }

    @Test
    void bitsPerStateGrowsWithTheTable() {
        Block wide = Block.builder(Identifier.of("strata:wide")).property(FACING).build();
        BlockStates.build(List.of(wide));

        assertEquals(4, BlockStates.count());
        assertEquals(2, BlockStates.bitsPerState(), "4 states fit in 2 bits");
    }

    @Test
    void bitsPerStateRoundsUpForNonPowersOfTwo() {
        Block a = Block.builder(Identifier.of("strata:a")).property(FACING).build();
        Block b = block("b");
        BlockStates.build(List.of(a, b));

        assertEquals(5, BlockStates.count());
        assertEquals(3, BlockStates.bitsPerState(), "5 states need 3 bits");
    }
}
