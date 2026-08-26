package engine.strata.api.data;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// DataColumnsTest
// ===============================================================

/**
 * Covers column-major tables: the round trip, the ragged-table guard, and the size
 * advantage over the row-major shape they exist to replace.
 */
final class DataColumnsTest {

    @Test
    void aTableSurvivesTheRoundTrip() {
        DataColumns table = DataColumns.builder()
                .ints("pos", new int[]{1, 500, 32000})
                .longs("seen", new long[]{-1L, 0L, 1L << 40})
                .doubles("charge", new double[]{0.0, 0.5, -2.25})
                .strings("owner", new String[]{"ana", "bo", "ana"})
                .booleans("locked", new boolean[]{true, false, true})
                .build();

        DataContainer container = DataContainer.create().putColumns("rows", table);
        DataColumns restored = DataContainer.decode(container.encode()).getColumns("rows");

        assertEquals(3, restored.rowCount());
        assertEquals(5, restored.columnCount());
        assertArrayEquals(new int[]{1, 500, 32000}, restored.ints("pos"));
        assertArrayEquals(new long[]{-1L, 0L, 1L << 40}, restored.longs("seen"));
        assertArrayEquals(new double[]{0.0, 0.5, -2.25}, restored.doubles("charge"));
        assertArrayEquals(new String[]{"ana", "bo", "ana"}, restored.strings("owner"));
        assertArrayEquals(new boolean[]{true, false, true}, restored.booleans("locked"));
        assertEquals(table, restored);
    }

    @Test
    void anEmptyTableRoundTrips() {
        DataColumns table = DataColumns.builder().ints("pos", new int[0]).build();

        DataContainer container = DataContainer.create().putColumns("rows", table);
        DataColumns restored = DataContainer.decode(container.encode()).getColumns("rows");

        assertEquals(0, restored.rowCount());
        assertEquals(1, restored.columnCount());
    }

    @Test
    void columnMajorBeatsRowMajorForBulkRecords() {
        /*
         * The reason this type exists. A thousand records written row-wise repeat
         * every field name a thousand times; written as columns each name appears
         * once. The atom table already removes the literal repetition, but a row-wise
         * encoding still spends an entry header and a key index per cell.
         */
        int rows = 1000;
        int[] positions = new int[rows];
        int[] timers = new int[rows];
        for (int i = 0; i < rows; i++) {
            positions[i] = i;
            timers[i] = i % 200;
        }

        DataContainer columnar = DataContainer.create().putColumns("rows",
                DataColumns.builder().ints("pos", positions).ints("timer", timers).build());

        DataList rowWise = DataList.of(DataType.COMPOUND);
        for (int i = 0; i < rows; i++) {
            rowWise.add(DataContainer.create()
                    .putInt("pos", positions[i])
                    .putInt("timer", timers[i]));
        }
        DataContainer rowMajor = DataContainer.create().putList("rows", rowWise);

        int columnarBytes = columnar.encode().length;
        int rowMajorBytes = rowMajor.encode().length;

        assertTrue(columnarBytes < rowMajorBytes / 2,
                "columnar was " + columnarBytes + " bytes against row-major " + rowMajorBytes);
    }

    @Test
    void repeatedStringsInAColumnAreStoredOnce() {
        String[] owners = new String[500];
        java.util.Arrays.fill(owners, "a-fairly-long-owner-name");

        DataContainer container = DataContainer.create().putColumns("rows",
                DataColumns.builder().strings("owner", owners).build());

        /* One copy of the string plus 500 one-or-two byte indices. */
        assertTrue(container.encode().length < 1200,
                "500 identical owners encoded to " + container.encode().length + " bytes");
    }

    // ===============================================================
    // Construction Rules
    // ===============================================================

    @Test
    void aRaggedTableIsRefused() {
        DataColumns.Builder builder = DataColumns.builder().ints("a", new int[]{1, 2, 3});

        assertThrows(IllegalArgumentException.class, () -> builder.ints("b", new int[]{1, 2}));
    }

    @Test
    void aDuplicateColumnIsRefused() {
        DataColumns.Builder builder = DataColumns.builder().ints("a", new int[]{1});

        assertThrows(IllegalArgumentException.class, () -> builder.ints("a", new int[]{2}));
    }

    @Test
    void aNullCellIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> DataColumns.builder().strings("owner", new String[]{"ana", null}));
    }

    @Test
    void readingAColumnAsTheWrongTypeIsRefused() {
        DataColumns table = DataColumns.builder().ints("pos", new int[]{1}).build();

        assertThrows(IllegalStateException.class, () -> table.doubles("pos"));
        assertThrows(IllegalStateException.class, () -> table.ints("missing"));
    }
}
