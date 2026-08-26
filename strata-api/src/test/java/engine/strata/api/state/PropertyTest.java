package engine.strata.api.state;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// PropertyTest
// ===============================================================

/**
 * Covers the three property kinds, with emphasis on value <em>ordering</em>:
 * declaration order determines state ids, and state ids reach save files and the
 * wire, so an accidental reorder is a data-compatibility break rather than a
 * cosmetic change.
 */
final class PropertyTest {

    private enum Direction { DOWN, UP, NORTH, SOUTH, WEST, EAST }

    private enum Half { BOTTOM, TOP }

    // ===============================================================
    // Naming
    // ===============================================================

    @Test
    void nameMustBeLowercaseIdentifier() {
        assertThrows(IllegalArgumentException.class, () -> BooleanProperty.of("Open"));
        assertThrows(IllegalArgumentException.class, () -> BooleanProperty.of("is open"));
        assertThrows(IllegalArgumentException.class, () -> BooleanProperty.of("open!"));
        assertThrows(IllegalArgumentException.class, () -> BooleanProperty.of(""));
    }

    @Test
    void legalNamesAreAccepted() {
        assertEquals("open", BooleanProperty.of("open").name());
        assertEquals("growth_stage", IntProperty.of("growth_stage", 0, 7).name());
        assertEquals("level2", BooleanProperty.of("level2").name());
    }

    @Test
    void propertiesAreComparedByIdentityNotName() {
        BooleanProperty first = BooleanProperty.of("open");
        BooleanProperty second = BooleanProperty.of("open");
        assertNotEquals(first, second,
                "two separately declared properties must stay distinct, so a block always "
                        + "refers to the exact constant it declared");
    }

    // ===============================================================
    // BooleanProperty
    // ===============================================================

    @Test
    void booleanValuesAreFalseThenTrue() {
        BooleanProperty open = BooleanProperty.of("open");
        assertEquals(List.of(false, true), open.values(),
                "false must come first so the default state is the 'off' variant");
        assertEquals(2, open.valueCount());
        assertEquals(0, open.indexOf(false));
        assertEquals(1, open.indexOf(true));
    }

    @Test
    void booleanRoundTripsThroughItsName() {
        BooleanProperty open = BooleanProperty.of("open");
        assertEquals("true", open.nameOf(true));
        assertEquals(Optional.of(true), open.parse("true"));
        assertEquals(Optional.of(false), open.parse("false"));
        assertEquals(Optional.empty(), open.parse("TRUE"));
        assertEquals(Optional.empty(), open.parse("yes"));
    }

    // ===============================================================
    // IntProperty
    // ===============================================================

    @Test
    void intRangeIsInclusiveAtBothEnds() {
        IntProperty stage = IntProperty.of("stage", 0, 7);
        assertEquals(8, stage.valueCount());
        assertEquals(List.of(0, 1, 2, 3, 4, 5, 6, 7), stage.values());
        assertEquals(0, stage.min());
        assertEquals(7, stage.max());
    }

    @Test
    void intRangeAcceptsNegativeBounds() {
        IntProperty offset = IntProperty.of("offset", -2, 2);
        assertEquals(5, offset.valueCount());
        assertEquals(List.of(-2, -1, 0, 1, 2), offset.values());
    }

    @Test
    void singleValueRangeIsLegal() {
        assertEquals(1, IntProperty.of("fixed", 3, 3).valueCount());
    }

    @Test
    void invertedRangeIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> IntProperty.of("bad", 5, 2));
    }

    @Test
    void absurdlyWideRangeIsRejectedWithGuidance() {
        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> IntProperty.of("burn_time", 0, 20_000));
        assertTrue(thrown.getMessage().contains("data channel"),
                "the message should point at the right home for unbounded values: "
                        + thrown.getMessage());
    }

    @Test
    void intParseRejectsOutOfRangeAndNonNumeric() {
        IntProperty stage = IntProperty.of("stage", 0, 7);
        assertEquals(Optional.of(4), stage.parse("4"));
        assertEquals(Optional.empty(), stage.parse("8"));
        assertEquals(Optional.empty(), stage.parse("-1"));
        assertEquals(Optional.empty(), stage.parse("four"));
        assertEquals(Optional.empty(), stage.parse(""));
    }

    // ===============================================================
    // EnumProperty
    // ===============================================================

    @Test
    void enumPropertyTakesEveryConstantInOrdinalOrder() {
        EnumProperty<Direction> facing = EnumProperty.of("facing", Direction.class);
        assertEquals(6, facing.valueCount());
        assertEquals(Direction.DOWN, facing.values().get(0));
        assertEquals(Direction.EAST, facing.values().get(5));
    }

    @Test
    void enumSubsetKeepsOnlyTheAllowedConstants() {
        EnumProperty<Direction> horizontal = EnumProperty.of("facing", Direction.class,
                Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST);

        assertEquals(4, horizontal.valueCount());
        assertFalse(horizontal.accepts(Direction.UP),
                "a horizontal facing must not accept a vertical value");
        assertTrue(horizontal.accepts(Direction.NORTH));
    }

    @Test
    void enumSubsetOrdersByOrdinalRegardlessOfArgumentOrder() {
        EnumProperty<Direction> a = EnumProperty.of("facing", Direction.class,
                Direction.EAST, Direction.NORTH, Direction.WEST, Direction.SOUTH);
        EnumProperty<Direction> b = EnumProperty.of("facing", Direction.class,
                Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST);

        assertEquals(a.values(), b.values(),
                "the same subset written in a different order must produce identical state "
                        + "ordering, or state ids would depend on how the declaration was typed");
    }

    @Test
    void enumRoundTripsThroughLowercaseNames() {
        EnumProperty<Half> half = EnumProperty.of("half", Half.class);
        assertEquals("bottom", half.nameOf(Half.BOTTOM));
        assertEquals(Optional.of(Half.TOP), half.parse("top"));
        assertEquals(Optional.empty(), half.parse("TOP"));
        assertEquals(Optional.empty(), half.parse("middle"));
    }

    @Test
    void namingAValueOutsideTheSubsetIsRejected() {
        EnumProperty<Direction> horizontal =
                EnumProperty.of("facing", Direction.class, Direction.NORTH, Direction.SOUTH);
        assertThrows(IllegalArgumentException.class, () -> horizontal.nameOf(Direction.UP));
    }

    @Test
    void emptyEnumSubsetIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> EnumProperty.of("facing", Direction.class, new Direction[0]));
    }

    // ===============================================================
    // Shared behaviour
    // ===============================================================

    @Test
    void acceptsRejectsNull() {
        assertFalse(BooleanProperty.of("open").accepts(null));
        assertFalse(IntProperty.of("stage", 0, 3).accepts(null));
    }

    @Test
    void indexOfReturnsMinusOneForUnknownValue() {
        assertEquals(-1, IntProperty.of("stage", 0, 3).indexOf(9));
    }
}
