package engine.strata.api.data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// DataColumns
// ===============================================================

/**
 * A table of scalar columns, stored column-major.
 *
 * <p>The shape {@link DataList} of {@link DataContainer} gets wrong at scale. A
 * thousand records written row-wise repeat every field name a thousand times and
 * materialise a thousand objects on the way back; the same thousand records written
 * as columns name each field once and read back as a handful of arrays. It is the
 * difference between a format that merely <em>can</em> store bulk data and one that
 * is cheap to.
 *
 * <p>Column-major also compresses considerably better, and not by a small margin:
 * a column of positions or timers holds values that resemble each other, whereas
 * interleaving them with unrelated fields destroys exactly the locality a
 * compressor looks for.
 *
 * <p>Columns hold scalars only &mdash; numbers, booleans and strings. Anything
 * nested belongs in a compound, and a table with a nested column is a sign the data
 * is not really tabular.
 *
 * <p>Immutable once built. Every column has the same length, checked at
 * construction, because a ragged table has no meaningful row count and the failure
 * would otherwise surface far away as an index error during encoding.
 */
public final class DataColumns {

    private final List<String> names;
    private final Map<String, DataType> types;
    private final Map<String, Object> columns;
    private final int rowCount;

    private DataColumns(List<String> names, Map<String, DataType> types,
                        Map<String, Object> columns, int rowCount) {
        this.names = List.copyOf(names);
        this.types = Collections.unmodifiableMap(types);
        this.columns = Collections.unmodifiableMap(columns);
        this.rowCount = rowCount;
    }

    // ===============================================================
    // Construction
    // ===============================================================

    /** @return a builder for a new table. */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Accumulates columns, checking as it goes that they describe one table.
     *
     * <p>Arrays are taken by reference and never copied. A caller building a table
     * for serialisation has just produced them and is handing them over; copying
     * every column would double the cost of the operation this type exists to make
     * cheap.
     */
    public static final class Builder {

        private final List<String> names = new ArrayList<>();
        private final Map<String, DataType> types = new LinkedHashMap<>();
        private final Map<String, Object> columns = new LinkedHashMap<>();
        private int rowCount = -1;

        private Builder() {
        }

        /**
         * Adds a column of whole numbers.
         *
         * @param name   the column name.
         * @param values the values; taken by reference.
         * @return this builder.
         */
        public Builder ints(String name, int[] values) {
            return column(name, DataType.INT, values, values.length);
        }

        /**
         * Adds a column of longs.
         *
         * @param name   the column name.
         * @param values the values; taken by reference.
         * @return this builder.
         */
        public Builder longs(String name, long[] values) {
            return column(name, DataType.LONG, values, values.length);
        }

        /**
         * Adds a column of doubles.
         *
         * @param name   the column name.
         * @param values the values; taken by reference.
         * @return this builder.
         */
        public Builder doubles(String name, double[] values) {
            return column(name, DataType.DOUBLE, values, values.length);
        }

        /**
         * Adds a column of strings.
         *
         * <p>Stored as atom indices, so a column whose values repeat &mdash; a block
         * identifier, an owner name &mdash; costs one index per row and one copy of
         * each distinct string for the whole container.
         *
         * @param name   the column name.
         * @param values the values; taken by reference.
         * @return this builder.
         */
        public Builder strings(String name, String[] values) {
            for (String value : values) {
                if (value == null) {
                    throw new IllegalArgumentException(
                            "Column '" + name + "' holds a null; a table "
                            + "has a value in every cell");
                }
            }
            return column(name, DataType.STRING, values, values.length);
        }

        /**
         * Adds a column of booleans.
         *
         * @param name   the column name.
         * @param values the values; taken by reference.
         * @return this builder.
         */
        public Builder booleans(String name, boolean[] values) {
            return column(name, DataType.BOOL, values, values.length);
        }

        private Builder column(String name, DataType type, Object values, int length) {
            if (name == null || name.isEmpty()) {
                throw new IllegalArgumentException(
                        "A column must be named");
            }
            if (types.containsKey(name)) {
                throw new IllegalArgumentException(
                        "Column '" + name + "' is declared twice");
            }
            if (rowCount == -1) {
                rowCount = length;
            } else if (rowCount != length) {
                throw new IllegalArgumentException(
                        "Column '" + name + "' has " + length
                        + " rows but the table has " + rowCount
                        + "; every column must describe the same rows");
            }
            names.add(name);
            types.put(name, type);
            columns.put(name, values);
            return this;
        }

        /** @return the immutable table. */
        public DataColumns build() {
            return new DataColumns(names, types, columns, Math.max(rowCount, 0));
        }
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return how many rows the table holds. */
    public int rowCount() {
        return rowCount;
    }

    /** @return how many columns it holds. */
    public int columnCount() {
        return names.size();
    }

    /** @return the column names, in declaration order. */
    public List<String> columnNames() {
        return names;
    }

    /**
     * @param name a column name.
     * @return its type, or {@code null} if there is no such column.
     */
    public DataType typeOf(String name) {
        return types.get(name);
    }

    /**
     * @param name a column name.
     * @return the column, by reference; callers must not mutate it.
     */
    public int[] ints(String name) {
        return (int[]) require(name, DataType.INT);
    }

    /**
     * @param name a column name.
     * @return the column, by reference; callers must not mutate it.
     */
    public long[] longs(String name) {
        return (long[]) require(name, DataType.LONG);
    }

    /**
     * @param name a column name.
     * @return the column, by reference; callers must not mutate it.
     */
    public double[] doubles(String name) {
        return (double[]) require(name, DataType.DOUBLE);
    }

    /**
     * @param name a column name.
     * @return the column, by reference; callers must not mutate it.
     */
    public String[] strings(String name) {
        return (String[]) require(name, DataType.STRING);
    }

    /**
     * @param name a column name.
     * @return the column, by reference; callers must not mutate it.
     */
    public boolean[] booleans(String name) {
        return (boolean[]) require(name, DataType.BOOL);
    }

    private Object require(String name, DataType expected) {
        DataType actual = types.get(name);
        if (actual == null) {
            throw new IllegalStateException(
                    "No column named '" + name + "'; the table has "
                    + names);
        }
        if (actual != expected) {
            throw new IllegalStateException(
                    "Column '" + name + "' holds " + actual + ", not "
                    + expected);
        }
        return columns.get(name);
    }

    /** Raw column access for the encoder, which switches on the declared type. */
    Object rawColumn(String name) {
        return columns.get(name);
    }

    @Override
    public String toString() {
        return "DataColumns[" + rowCount + " rows x " + names.size() + " columns " + names + "]";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DataColumns other)) return false;
        if (rowCount != other.rowCount || !names.equals(other.names)
                || !types.equals(other.types)) {
            return false;
        }
        for (String name : names) {
            if (!columnsEqual(types.get(name), columns.get(name), other.columns.get(name))) {
                return false;
            }
        }
        return true;
    }

    private static boolean columnsEqual(DataType type, Object a, Object b) {
        return switch (type) {
            case INT -> java.util.Arrays.equals((int[]) a, (int[]) b);
            case LONG -> java.util.Arrays.equals((long[]) a, (long[]) b);
            case DOUBLE -> java.util.Arrays.equals((double[]) a, (double[]) b);
            case STRING -> java.util.Arrays.equals((String[]) a, (String[]) b);
            case BOOL -> java.util.Arrays.equals((boolean[]) a, (boolean[]) b);
            default -> false;
        };
    }

    @Override
    public int hashCode() {
        return 31 * names.hashCode() + rowCount;
    }
}
