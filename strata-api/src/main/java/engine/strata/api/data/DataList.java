package engine.strata.api.data;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

// ===============================================================
// DataList
// ===============================================================

/**
 * An ordered, homogeneous sequence of values inside a {@link DataContainer}.
 *
 * <p>Homogeneous by construction, and that is the point: the element type is
 * written once for the whole list rather than once per element, so a list of two
 * hundred integers spends one byte on type information instead of two hundred. A
 * heterogeneous sequence is a modelling mistake here &mdash; if the elements are
 * genuinely different things, they are fields of a compound, not entries in a list.
 *
 * <p>A list whose elements are compounds is the row-major shape. It is correct and
 * supported, but for a channel with many similarly-shaped rows
 * {@link DataType#COLUMNS} exists precisely because this is the wrong layout at
 * scale: it repeats the field names per row and materialises an object per row on
 * the way back.
 */
public final class DataList {

    private final DataType elementType;
    private final List<Object> values;

    private DataList(DataType elementType, List<Object> values) {
        this.elementType = elementType;
        this.values = values;
    }

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates an empty list of a declared element type.
     *
     * @param elementType what the list will hold.
     * @return the empty list.
     */
    public static DataList of(DataType elementType) {
        if (elementType == DataType.END) {
            throw new IllegalArgumentException(
                    "END is a terminator, not a value type");
        }
        return new DataList(elementType, new ArrayList<>());
    }

    /**
     * @param values the integers to hold.
     * @return a list of them.
     */
    public static DataList ofInts(int... values) {
        DataList list = of(DataType.INT);
        for (int value : values) {
            list.values.add(value);
        }
        return list;
    }

    /**
     * @param values the longs to hold.
     * @return a list of them.
     */
    public static DataList ofLongs(long... values) {
        DataList list = of(DataType.LONG);
        for (long value : values) {
            list.values.add(value);
        }
        return list;
    }

    /**
     * @param values the doubles to hold.
     * @return a list of them.
     */
    public static DataList ofDoubles(double... values) {
        DataList list = of(DataType.DOUBLE);
        for (double value : values) {
            list.values.add(value);
        }
        return list;
    }

    /**
     * @param values the strings to hold.
     * @return a list of them.
     */
    public static DataList ofStrings(String... values) {
        DataList list = of(DataType.STRING);
        list.values.addAll(Arrays.asList(values));
        return list;
    }

    /**
     * @param values the compounds to hold.
     * @return a list of them.
     */
    public static DataList ofCompounds(DataContainer... values) {
        DataList list = of(DataType.COMPOUND);
        list.values.addAll(Arrays.asList(values));
        return list;
    }

    // ===============================================================
    // Mutation
    // ===============================================================

    /**
     * Appends a value.
     *
     * @param value the value; must match this list's element type.
     * @return this list, for chaining.
     * @throws IllegalArgumentException if the value does not match the element type.
     */
    public DataList add(Object value) {
        if (value == null) {
            throw new IllegalArgumentException(
                    "A list of " + elementType + " cannot hold null; omit the "
                    + "entry instead");
        }
        if (!matchesElementType(value)) {
            throw new IllegalArgumentException(
                    value.getClass().getSimpleName() + " does not belong "
                    + "in a list of " + elementType + "; a list holds one type so its elements need "
                    + "no per-element tag");
        }
        values.add(value);
        return this;
    }

    private boolean matchesElementType(Object value) {
        return switch (elementType) {
            case BYTE -> value instanceof Byte;
            case SHORT -> value instanceof Short;
            case INT -> value instanceof Integer;
            case LONG -> value instanceof Long;
            case FLOAT -> value instanceof Float;
            case DOUBLE -> value instanceof Double;
            case STRING -> value instanceof String;
            case BOOL -> value instanceof Boolean;
            case BYTES -> value instanceof byte[];
            case LIST -> value instanceof DataList;
            case COMPOUND -> value instanceof DataContainer;
            case COLUMNS, END -> false;
        };
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return what this list holds. */
    public DataType elementType() {
        return elementType;
    }

    /** @return how many elements it holds. */
    public int size() {
        return values.size();
    }

    /** @return {@code true} if it holds none. */
    public boolean isEmpty() {
        return values.isEmpty();
    }

    /**
     * @param index the position.
     * @return the raw element.
     */
    public Object get(int index) {
        return values.get(index);
    }

    /**
     * @param index the position.
     * @return the element as an {@code int}.
     * @throws IllegalStateException if this list does not hold whole numbers.
     */
    public int getInt(int index) {
        requireIntegral();
        return ((Number) values.get(index)).intValue();
    }

    /**
     * @param index the position.
     * @return the element as a {@code long}.
     * @throws IllegalStateException if this list does not hold whole numbers.
     */
    public long getLong(int index) {
        requireIntegral();
        return ((Number) values.get(index)).longValue();
    }

    /**
     * @param index the position.
     * @return the element as a {@code double}.
     * @throws IllegalStateException if this list does not hold numbers.
     */
    public double getDouble(int index) {
        if (!elementType.isIntegral() && elementType != DataType.FLOAT
                && elementType != DataType.DOUBLE) {
            throw new IllegalStateException(
                    "A list of " + elementType + " does not hold numbers");
        }
        return ((Number) values.get(index)).doubleValue();
    }

    /**
     * @param index the position.
     * @return the element as a string.
     * @throws IllegalStateException if this list does not hold strings.
     */
    public String getString(int index) {
        if (elementType != DataType.STRING) {
            throw new IllegalStateException(
                    "A list of " + elementType + " does not hold strings");
        }
        return (String) values.get(index);
    }

    /**
     * @param index the position.
     * @return the element as a compound.
     * @throws IllegalStateException if this list does not hold compounds.
     */
    public DataContainer getCompound(int index) {
        if (elementType != DataType.COMPOUND) {
            throw new IllegalStateException(
                    "A list of " + elementType + " does not hold compounds");
        }
        return (DataContainer) values.get(index);
    }

    private void requireIntegral() {
        if (!elementType.isIntegral()) {
            throw new IllegalStateException(
                    "A list of " + elementType + " does not hold whole numbers");
        }
    }

    /** @return a deep copy, so nothing shares mutable structure with this list. */
    public DataList copy() {
        DataList copied = of(elementType);
        for (Object value : values) {
            copied.values.add(switch (value) {
                case DataContainer compound -> compound.copy();
                case DataList nested -> nested.copy();
                case byte[] bytes -> bytes.clone();
                default -> value;
            });
        }
        return copied;
    }

    @Override
    public String toString() {
        return "DataList[" + elementType + " x " + values.size() + "]";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DataList other)) return false;
        if (elementType != other.elementType || values.size() != other.values.size()) {
            return false;
        }
        for (int i = 0; i < values.size(); i++) {
            if (!DataContainer.valuesEqual(values.get(i), other.values.get(i))) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        return 31 * elementType.hashCode() + values.size();
    }
}
