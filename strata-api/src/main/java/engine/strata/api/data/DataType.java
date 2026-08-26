package engine.strata.api.data;

// ===============================================================
// DataType
// ===============================================================

/**
 * The kind of value a {@link DataContainer} entry holds.
 *
 * <p>Ids occupy the low five bits of an entry's header byte, leaving three bits of
 * flags and twenty spare ids. {@link #BOOL} uses one of those flag bits to carry its
 * value, so a boolean costs a single byte including its type &mdash; there is no
 * payload at all.
 *
 * <p>The numeric ids are part of the stored format and must never be reassigned.
 * Adding a type takes the next free id; removing one leaves its id retired, exactly
 * as a retired compression codec keeps its slot, so old data fails with a message
 * naming the cause rather than being reinterpreted as whatever claimed the id next.
 */
public enum DataType {

    /** Terminates a compound body. Never appears as a value. */
    END(0),

    /** One byte, stored raw. */
    BYTE(1),

    /** Zig-zag varint. */
    SHORT(2),

    /** Zig-zag varint. */
    INT(3),

    /** Zig-zag varlong. */
    LONG(4),

    /** Four bytes, IEEE 754. */
    FLOAT(5),

    /** Eight bytes, IEEE 754. */
    DOUBLE(6),

    /** A varint index into the container's atom table. */
    STRING(7),

    /** Carried in the header byte's flag bit; no payload. */
    BOOL(8),

    /**
     * A varint length followed by raw bytes.
     *
     * <p>The escape hatch for data that is already binary and has its own encoding
     * &mdash; a packed bitset, a thumbnail, a nested payload from an addon that
     * would rather own its own format. Deliberately opaque: nothing here inspects it.
     */
    BYTES(9),

    /** A varint count, one element type, then bare values. */
    LIST(10),

    /** Entries until {@link #END}. */
    COMPOUND(11),

    /**
     * A row count, a column count, then per column a name, a scalar type, and its
     * values run contiguously.
     *
     * <p>Row-major encoding of a table with many rows repeats the field names per
     * row and materialises an object per row on the way back; a column run does
     * neither, and compresses considerably better because like values sit together.
     */
    COLUMNS(12);

    /** Bits of an entry header byte occupied by the type id. */
    static final int TYPE_MASK = 0x1F;

    /** How far the flag bits sit above the type id. */
    static final int FLAG_SHIFT = 5;

    /** Flag bit carrying a {@link #BOOL} value. */
    static final int FLAG_BOOL_VALUE = 1;

    private static final DataType[] BY_ID = buildLookup();

    private final int id;

    DataType(int id) {
        this.id = id;
    }

    /** @return the id stored in an entry's header byte. */
    public int id() {
        return id;
    }

    /**
     * Resolves a type from its stored id.
     *
     * @param id the id from an entry header byte.
     * @return the type.
     * @throws IllegalArgumentException if no type claims that id, which means the
     *                                  data was written by a build with types this
     *                                  one does not have.
     */
    public static DataType byId(int id) {
        if (id < 0 || id >= BY_ID.length || BY_ID[id] == null) {
            throw new IllegalArgumentException(
                    "No data type has id " + id + "; the data was written "
                    + "with a type this build does not implement");
        }
        return BY_ID[id];
    }

    /**
     * @return {@code true} if a value of this type is a single number or string
     *         rather than a nested structure.
     */
    public boolean isScalar() {
        return switch (this) {
            case BYTE, SHORT, INT, LONG, FLOAT, DOUBLE, STRING, BOOL, BYTES -> true;
            case END, LIST, COMPOUND, COLUMNS -> false;
        };
    }

    /**
     * @return {@code true} if this type holds a whole number, so it can widen into
     *         any larger integral type without loss.
     */
    public boolean isIntegral() {
        return this == BYTE || this == SHORT || this == INT || this == LONG;
    }

    private static DataType[] buildLookup() {
        int highest = 0;
        for (DataType type : values()) {
            highest = Math.max(highest, type.id);
        }
        DataType[] lookup = new DataType[highest + 1];
        for (DataType type : values()) {
            lookup[type.id] = type;
        }
        return lookup;
    }
}
