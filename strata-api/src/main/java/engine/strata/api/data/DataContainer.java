package engine.strata.api.data;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A tree of named values: the unit that gets stored, sent, versioned, and attached to
 * worlds, chunks and entities. Encoded with one atom table per container covering keys and
 * string values alike, zig-zag varints for whole numbers, and lists that declare their
 * element type once.
 *
 * <p>The format knows about numbers, strings and structure and deliberately nothing else;
 * game types reach it through {@link DataCodec}.
 *
 * <p><b>Unknown keys survive.</b> A container round-trips every entry it read, including
 * ones this build has no idea about, so playing once without an addon installed does not
 * silently delete the data that addon was keeping. A decoder that drops what it does not
 * recognise cannot be taught to preserve it afterwards.
 *
 * <p>Not thread-safe. A container is owned by whatever holds it; share through
 * {@link #copy()}.
 */
public final class DataContainer {

    /**
     * The encoding version written into every container. Independent of the engine, save
     * and region versions: a container is stored inside chunk payloads, world metadata and
     * network frames, all of which version separately, so it carries its own.
     */
    public static final int FORMAT_VERSION = 1;

    /** Leading magic, {@code "STRD"}. */
    private static final int MAGIC = 0x53545244;

    /**
     * Reserved key recording the {@link DataCodec#version()} that produced this container.
     * Starts with a character no ordinary field name uses, so a codec cannot collide with
     * it by accident.
     */
    private static final String CODEC_VERSION_KEY = "#v";

    /**
     * Bounds on anything a length prefix can ask for, checked before allocating. A length
     * field is the one part of untrusted data that can be turned into an out-of-memory
     * condition without the sender providing any data to back it up.
     */
    private static final int MAX_ATOMS = 1 << 20;
    private static final int MAX_BYTES_LENGTH = 1 << 24;
    private static final int MAX_LIST_SIZE = 1 << 24;
    private static final int MAX_ATOM_LENGTH = 1 << 16;

    /**
     * Entries in insertion order, so encoding is deterministic: the same container must
     * produce identical bytes every time, or a chunk is rewritten on every save and no two
     * builds can compare payloads.
     */
    private Map<String, Object> values;

    /**
     * The bytes this container was decoded from, held until something changes it and
     * handed straight back from {@link #encode()}. A chunk's stored data is overwhelmingly
     * passed through — loaded, never looked at, written back unchanged — and decoding a
     * tree of boxed values to rebuild identical bytes is waste paid on every load.
     *
     * <p>Reading does not discard them, because reading cannot change what should be
     * written. Only a mutation does, and the container then re-encodes normally.
     */
    private byte[] rawEncoded;

    private DataContainer() {
    }

    /** A new, empty container. */
    public static DataContainer create() {
        DataContainer container = new DataContainer();
        container.values = new LinkedHashMap<>();
        return container;
    }

    /**
     * Wraps bytes previously produced by {@link #encode()} without parsing them, for data
     * being carried rather than read. Parsing happens on first access, and never at all if
     * there is none.
     *
     * <p>The array is held by reference and must not be modified afterwards.
     */
    public static DataContainer lazy(byte[] encoded) {
        if (encoded == null || encoded.length < 5) {
            throw new IllegalArgumentException(
                    "Data is empty or truncated");
        }
        DataContainer container = new DataContainer();
        container.rawEncoded = encoded;
        return container;
    }

    /**
     * The parsed entries, decoding the source bytes on first use. Every read and write goes
     * through here rather than touching the map, which is what makes the deferral
     * invisible to callers.
     */
    private Map<String, Object> entries() {
        if (values == null) {
            values = decodeEntries(rawEncoded);
        }
        return values;
    }

    /**
     * Marks the container as no longer matching its source bytes. Every mutation must call
     * it, or {@link #encode()} writes the pre-change bytes and silently discards the edit.
     */
    private void markMutated() {
        /*
         * Parse before dropping the bytes, not after: dropping them first leaves nothing
         * for the deferred parse to read, and the entries about to be changed vanish.
         */
        entries();
        rawEncoded = null;
    }

    // ===============================================================
    // Writing
    // ===============================================================

    public DataContainer putByte(String key, byte value) {
        return put(key, value);
    }

    public DataContainer putShort(String key, short value) {
        return put(key, value);
    }

    public DataContainer putInt(String key, int value) {
        return put(key, value);
    }

    public DataContainer putLong(String key, long value) {
        return put(key, value);
    }

    public DataContainer putFloat(String key, float value) {
        return put(key, value);
    }

    public DataContainer putDouble(String key, double value) {
        return put(key, value);
    }

    public DataContainer putBoolean(String key, boolean value) {
        return put(key, value);
    }

    public DataContainer putString(String key, String value) {
        return put(key, requireValue(key, value));
    }

    /**
     * Stores an opaque binary blob, for data that already has its own encoding. Stored by
     * reference, so the caller must not mutate it afterwards.
     */
    public DataContainer putBytes(String key, byte[] value) {
        return put(key, requireValue(key, value));
    }

    public DataContainer putCompound(String key, DataContainer value) {
        return put(key, requireValue(key, value));
    }

    public DataContainer putList(String key, DataList value) {
        return put(key, requireValue(key, value));
    }

    /** Stores a column-major table. */
    public DataContainer putColumns(String key, DataColumns value) {
        return put(key, requireValue(key, value));
    }

    /** Stores a custom type through its codec. */
    public <T> DataContainer put(String key, DataCodec<T> codec, T value) {
        return put(key, codec.toContainer(requireValue(key, value)));
    }

    /** Stores a sequence of a custom type through its codec. */
    public <T> DataContainer putList(String key, DataCodec<T> codec, List<T> values) {
        return put(key, codec.toList(requireValue(key, values)));
    }

    /** Records the codec shape version that produced this container. */
    void stampCodecVersion(int version) {
        markMutated();
        entries().put(CODEC_VERSION_KEY, version);
    }

    private DataContainer put(String key, Object value) {
        if (key == null || key.isEmpty()) {
            throw new IllegalArgumentException(
                    "A field name must not be null or empty");
        }
        markMutated();
        entries().put(key, value);
        return this;
    }

    private static <T> T requireValue(String key, T value) {
        if (value == null) {
            throw new IllegalArgumentException(
                    "'" + key + "' cannot be null; omit the entry "
                    + "instead, and read it back with a fallback");
        }
        return value;
    }

    // ===============================================================
    // Reading
    // ===============================================================

    /**
     * The {@link DataCodec#version()} of the codec that wrote this container, or {@code 0}
     * if none was recorded — what a decoder consults to tell an older shape from the
     * current one.
     */
    public int codecVersion() {
        return getInt(CODEC_VERSION_KEY, 0);
    }

    public byte getByte(String key) {
        return (byte) requireIntegral(key);
    }

    public short getShort(String key) {
        return (short) requireIntegral(key);
    }

    public int getInt(String key) {
        return (int) requireIntegral(key);
    }

    public long getLong(String key) {
        return requireIntegral(key);
    }

    public int getInt(String key, int fallback) {
        return contains(key) ? getInt(key) : fallback;
    }

    public long getLong(String key, long fallback) {
        return contains(key) ? getLong(key) : fallback;
    }

    public float getFloat(String key) {
        return (float) requireDecimal(key);
    }

    public double getDouble(String key) {
        return requireDecimal(key);
    }

    public double getDouble(String key, double fallback) {
        return contains(key) ? getDouble(key) : fallback;
    }

    public boolean getBoolean(String key) {
        return require(key, Boolean.class, DataType.BOOL);
    }

    public boolean getBoolean(String key, boolean fallback) {
        return contains(key) ? getBoolean(key) : fallback;
    }

    public String getString(String key) {
        return require(key, String.class, DataType.STRING);
    }

    public String getString(String key, String fallback) {
        return contains(key) ? getString(key) : fallback;
    }

    /** The blob, by reference; callers must not mutate it. */
    public byte[] getBytes(String key) {
        return require(key, byte[].class, DataType.BYTES);
    }

    public DataContainer getCompound(String key) {
        return require(key, DataContainer.class, DataType.COMPOUND);
    }

    public DataList getList(String key) {
        return require(key, DataList.class, DataType.LIST);
    }

    public DataColumns getColumns(String key) {
        return require(key, DataColumns.class, DataType.COLUMNS);
    }

    /** Reads a custom type through its codec. */
    public <T> T get(String key, DataCodec<T> codec) {
        return codec.decode(getCompound(key));
    }

    /** Reads a custom type, or {@code fallback} when the field is absent. */
    public <T> T get(String key, DataCodec<T> codec, T fallback) {
        return contains(key) ? get(key, codec) : fallback;
    }

    /**
     * Reads a sequence of a custom type through its codec, or an empty list when the field
     * is absent.
     */
    public <T> List<T> getList(String key, DataCodec<T> codec) {
        return contains(key) ? codec.fromList(getList(key)) : List.of();
    }

    // ===============================================================
    // Query
    // ===============================================================

    public boolean contains(String key) {
        return entries().containsKey(key);
    }

    /** A field's type, or {@code null} if it is absent. */
    public DataType typeOf(String key) {
        Object value = entries().get(key);
        return value == null ? null : typeOfValue(value);
    }

    /** Every field name, in insertion order. */
    public Set<String> keys() {
        return Collections.unmodifiableSet(entries().keySet());
    }

    /**
     * Whether a key is engine bookkeeping rather than a stored field.
     *
     * <p><b>A codec that enumerates {@link #keys()} must skip these.</b> Most containers
     * have fixed field names and never notice, but one whose keys are open-ended — a map
     * keyed by {@code Identifier}, say — walks straight into the codec version stamp and
     * tries to read it as an entry.
     *
     * <p>Reserved keys start with a character no ordinary field name uses, which is what
     * lets them share the container without a codec being able to collide with one.
     */
    public static boolean isReserved(String key) {
        return key != null && key.startsWith("#");
    }

    public int size() {
        return entries().size();
    }

    public boolean isEmpty() {
        return entries().isEmpty();
    }

    /** Removes a field, reporting whether it was present. */
    public boolean remove(String key) {
        markMutated();
        return entries().remove(key) != null;
    }

    /**
     * Renames a field, keeping its value and moving it to the end of the order. The
     * commonest migration step there is.
     */
    public DataContainer renameKey(String from, String to) {
        if (!contains(from)) {
            return this;
        }
        markMutated();
        Object value = entries().remove(from);
        put(to, value);
        return this;
    }

    /** A deep copy, sharing no mutable structure with this container. */
    public DataContainer copy() {
        if (values == null && rawEncoded != null) {
            /*
             * Never parsed, so there is no object graph to walk and the source bytes are
             * already an immutable snapshot.
             */
            return lazy(rawEncoded);
        }

        DataContainer copied = create();
        for (Map.Entry<String, Object> entry : entries().entrySet()) {
            copied.entries().put(entry.getKey(), switch (entry.getValue()) {
                case DataContainer compound -> compound.copy();
                case DataList list -> list.copy();
                case byte[] bytes -> bytes.clone();
                default -> entry.getValue();
            });
        }
        return copied;
    }

    // ===============================================================
    // Typed Access Helpers
    // ===============================================================

    private long requireIntegral(String key) {
        Object value = requirePresent(key);
        if (!(value instanceof Number number) || !typeOfValue(value).isIntegral()) {
            throw new IllegalStateException(mismatch(key, value, "a whole number"));
        }
        return number.longValue();
    }

    private double requireDecimal(String key) {
        Object value = requirePresent(key);
        if (!(value instanceof Number number)) {
            throw new IllegalStateException(mismatch(key, value, "a number"));
        }
        return number.doubleValue();
    }

    @SuppressWarnings("unchecked")
    private <T> T require(String key, Class<T> expected, DataType expectedType) {
        Object value = requirePresent(key);
        if (!expected.isInstance(value)) {
            throw new IllegalStateException(mismatch(key, value, expectedType.toString()));
        }
        return (T) value;
    }

    private Object requirePresent(String key) {
        Object value = entries().get(key);
        if (value == null) {
            throw new IllegalStateException(
                    "No field named '" + key + "'; it holds "
                    + entries().keySet() + ". Use the fallback overload if the field is optional.");
        }
        return value;
    }

    private String mismatch(String key, Object value, String expected) {
        return "'" + key + "' holds " + typeOfValue(value)
                + ", not " + expected;
    }

    private static DataType typeOfValue(Object value) {
        return switch (value) {
            case Byte ignored -> DataType.BYTE;
            case Short ignored -> DataType.SHORT;
            case Integer ignored -> DataType.INT;
            case Long ignored -> DataType.LONG;
            case Float ignored -> DataType.FLOAT;
            case Double ignored -> DataType.DOUBLE;
            case String ignored -> DataType.STRING;
            case Boolean ignored -> DataType.BOOL;
            case byte[] ignored -> DataType.BYTES;
            case DataList ignored -> DataType.LIST;
            case DataColumns ignored -> DataType.COLUMNS;
            case DataContainer ignored -> DataType.COMPOUND;
            default -> throw new IllegalStateException(
                    value.getClass().getName()
                    + " is not a storable value; express it with a DataCodec");
        };
    }

    // ===============================================================
    // Encoding
    // ===============================================================

    /**
     * Encodes this container: magic, format version, the atom table, then the root
     * compound body with every key and string written as a varint index into that table.
     */
    public byte[] encode() {
        if (rawEncoded != null) {
            /*
             * Unchanged since it was read, so the source bytes are still the bytes to
             * write. Copied because the caller owns what it gets back.
             */
            return rawEncoded.clone();
        }

        List<String> atoms = new ArrayList<>();
        Map<String, Integer> atomIndex = new LinkedHashMap<>();
        collectAtoms(this, atoms, atomIndex);

        ByteArrayOutputStream bytes = new ByteArrayOutputStream(256);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            VarInts.write(out, FORMAT_VERSION);

            VarInts.write(out, atoms.size());
            for (String atom : atoms) {
                byte[] utf8 = atom.getBytes(StandardCharsets.UTF_8);
                VarInts.write(out, utf8.length);
                out.write(utf8);
            }

            writeCompound(out, this, atomIndex);
        } catch (IOException e) {
            /* A ByteArrayOutputStream cannot fail; anything here is a genuine defect. */
            throw new UncheckedIOException(
                    "Encoding failed", e);
        }
        return bytes.toByteArray();
    }

    /**
     * Walks the tree gathering every distinct key and string value into one table.
     * Interning the <em>values</em> is what collapses a chunk full of block entities all
     * naming the same handful of identifiers, and it is free beside the table keys need
     * anyway.
     */
    private static void collectAtoms(DataContainer container,
                                     List<String> atoms, Map<String, Integer> index) {
        for (Map.Entry<String, Object> entry : container.entries().entrySet()) {
            intern(entry.getKey(), atoms, index);
            collectValueAtoms(entry.getValue(), atoms, index);
        }
    }

    private static void collectValueAtoms(Object value,
                                          List<String> atoms, Map<String, Integer> index) {
        switch (value) {
            case String text -> intern(text, atoms, index);
            case DataContainer compound -> collectAtoms(compound, atoms, index);
            case DataList list -> {
                for (int i = 0; i < list.size(); i++) {
                    collectValueAtoms(list.get(i), atoms, index);
                }
            }
            case DataColumns table -> {
                for (String column : table.columnNames()) {
                    intern(column, atoms, index);
                    if (table.typeOf(column) == DataType.STRING) {
                        /*
                         * A repeated value costs one index per row and one copy for the
                         * container, which is what makes a column of identifiers cheap.
                         */
                        for (String cell : table.strings(column)) {
                            intern(cell, atoms, index);
                        }
                    }
                }
            }
            default -> { /* Scalars carry no atoms. */ }
        }
    }

    private static void intern(String text, List<String> atoms, Map<String, Integer> index) {
        if (index.putIfAbsent(text, atoms.size()) == null) {
            atoms.add(text);
        }
    }

    private static void writeCompound(DataOutputStream out, DataContainer container,
                                      Map<String, Integer> atomIndex) throws IOException {
        for (Map.Entry<String, Object> entry : container.entries().entrySet()) {
            Object value = entry.getValue();
            DataType type = typeOfValue(value);

            int flags = (type == DataType.BOOL && (Boolean) value) ? DataType.FLAG_BOOL_VALUE : 0;
            out.writeByte(type.id() | (flags << DataType.FLAG_SHIFT));
            VarInts.write(out, atomIndex.get(entry.getKey()));
            writeValue(out, type, value, atomIndex);
        }
        out.writeByte(DataType.END.id());
    }

    private static void writeValue(DataOutputStream out, DataType type, Object value,
                                   Map<String, Integer> atomIndex) throws IOException {
        switch (type) {
            case BYTE -> out.writeByte((Byte) value);
            case SHORT -> VarInts.writeZigZag(out, (Short) value);
            case INT -> VarInts.writeZigZag(out, (Integer) value);
            case LONG -> VarInts.writeZigZagLong(out, (Long) value);
            case FLOAT -> out.writeFloat((Float) value);
            case DOUBLE -> out.writeDouble((Double) value);
            case STRING -> VarInts.write(out, atomIndex.get((String) value));
            case BOOL -> { /* Carried in the header byte's flag bit. */ }
            case BYTES -> {
                byte[] blob = (byte[]) value;
                VarInts.write(out, blob.length);
                out.write(blob);
            }
            case COMPOUND -> writeCompound(out, (DataContainer) value, atomIndex);
            case LIST -> {
                DataList list = (DataList) value;
                out.writeByte(list.elementType().id());
                VarInts.write(out, list.size());
                for (int i = 0; i < list.size(); i++) {
                    Object element = list.get(i);
                    if (list.elementType() == DataType.BOOL) {
                        /*
                         * A list element has no header byte to hide a flag in, so a boolean
                         * costs a byte here rather than nothing.
                         */
                        out.writeByte(((Boolean) element) ? 1 : 0);
                    } else {
                        writeValue(out, list.elementType(), element, atomIndex);
                    }
                }
            }
            case COLUMNS -> writeColumns(out, (DataColumns) value, atomIndex);
            case END -> throw new IllegalStateException(
                    type + " cannot be written as a value");
        }
    }

    /**
     * Writes a table column by column: each name once, its values contiguous. A
     * thousand-row table costs one name per column instead of one per cell, and a
     * compressor sees runs of similar values rather than interleaved fields.
     */
    private static void writeColumns(DataOutputStream out, DataColumns table,
                                     Map<String, Integer> atomIndex) throws IOException {
        VarInts.write(out, table.rowCount());
        VarInts.write(out, table.columnCount());

        for (String name : table.columnNames()) {
            DataType type = table.typeOf(name);
            VarInts.write(out, atomIndex.get(name));
            out.writeByte(type.id());

            Object column = table.rawColumn(name);
            switch (type) {
                case INT -> {
                    for (int value : (int[]) column) {
                        VarInts.writeZigZag(out, value);
                    }
                }
                case LONG -> {
                    for (long value : (long[]) column) {
                        VarInts.writeZigZagLong(out, value);
                    }
                }
                case DOUBLE -> {
                    for (double value : (double[]) column) {
                        out.writeDouble(value);
                    }
                }
                case STRING -> {
                    for (String value : (String[]) column) {
                        VarInts.write(out, atomIndex.get(value));
                    }
                }
                case BOOL -> {
                    for (boolean value : (boolean[]) column) {
                        out.writeByte(value ? 1 : 0);
                    }
                }
                default -> throw new IllegalStateException(
                        "Column '" + name + "' holds " + type
                        + ", which is not a scalar column type");
            }
        }
    }

    // ===============================================================
    // Decoding
    // ===============================================================

    /**
     * Decodes a container written by {@link #encode()} — the single point at which stored
     * data re-enters the engine, and where a migration from an older
     * {@link #FORMAT_VERSION} belongs.
     *
     * @throws IllegalArgumentException if the data is not a container, is truncated, or
     *                                  was written by an incompatible build.
     */
    public static DataContainer decode(byte[] data) {
        DataContainer container = lazy(data);
        container.entries();
        return container;
    }

    /**
     * Parses encoded bytes into the entry map. Split from {@link #decode(byte[])} so
     * {@link #lazy(byte[])} can defer the same work rather than duplicate it.
     */
    private static Map<String, Object> decodeEntries(byte[] data) {
        if (data == null || data.length < 5) {
            throw new IllegalArgumentException(
                    "Data is empty or truncated");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(data))) {
            int magic = in.readInt();
            if (magic != MAGIC) {
                throw new IllegalArgumentException(
                        "Not a data container (magic 0x"
                        + Integer.toHexString(magic) + ")");
            }

            int version = VarInts.read(in);
            if (version != FORMAT_VERSION) {
                throw new IllegalArgumentException(
                        "Container format version " + version
                        + " cannot be read by this build, which reads version " + FORMAT_VERSION);
            }

            int atomCount = VarInts.read(in);
            if (atomCount > MAX_ATOMS) {
                throw new IllegalArgumentException(
                        "Data declares " + atomCount
                        + " atoms, past the limit of " + MAX_ATOMS);
            }
            String[] atoms = new String[atomCount];
            for (int i = 0; i < atomCount; i++) {
                int length = VarInts.read(in);
                if (length > MAX_ATOM_LENGTH) {
                    throw new IllegalArgumentException(
                            "Atom " + i + " declares " + length
                            + " bytes, past the limit of " + MAX_ATOM_LENGTH);
                }
                byte[] utf8 = new byte[length];
                in.readFully(utf8);
                atoms[i] = new String(utf8, StandardCharsets.UTF_8);
            }

            return readCompound(in, atoms).values;
        } catch (IOException e) {
            throw new IllegalArgumentException(
                    "Data is malformed or truncated", e);
        }
    }

    private static DataContainer readCompound(DataInputStream in, String[] atoms)
            throws IOException {
        DataContainer container = create();
        while (true) {
            int header = in.readByte() & 0xFF;
            DataType type = DataType.byId(header & DataType.TYPE_MASK);
            if (type == DataType.END) {
                return container;
            }
            int flags = header >>> DataType.FLAG_SHIFT;
            String key = atom(atoms, VarInts.read(in));
            container.entries().put(key, readValue(in, type, flags, atoms));
        }
    }

    private static Object readValue(DataInputStream in, DataType type, int flags, String[] atoms)
            throws IOException {
        return switch (type) {
            case BYTE -> in.readByte();
            case SHORT -> (short) VarInts.readZigZag(in);
            case INT -> VarInts.readZigZag(in);
            case LONG -> VarInts.readZigZagLong(in);
            case FLOAT -> in.readFloat();
            case DOUBLE -> in.readDouble();
            case STRING -> atom(atoms, VarInts.read(in));
            case BOOL -> (flags & DataType.FLAG_BOOL_VALUE) != 0;
            case BYTES -> {
                int length = VarInts.read(in);
                if (length > MAX_BYTES_LENGTH) {
                    throw new IllegalArgumentException(
                            "A blob declares " + length
                            + " bytes, past the limit of " + MAX_BYTES_LENGTH);
                }
                byte[] blob = new byte[length];
                in.readFully(blob);
                yield blob;
            }
            case COMPOUND -> readCompound(in, atoms);
            case LIST -> readList(in, atoms);
            case COLUMNS -> readColumns(in, atoms);
            case END -> throw new IllegalArgumentException(
                    type + " cannot appear as a value");
        };
    }

    private static DataColumns readColumns(DataInputStream in, String[] atoms) throws IOException {
        int rowCount = VarInts.read(in);
        int columnCount = VarInts.read(in);
        if (rowCount > MAX_LIST_SIZE || columnCount > MAX_LIST_SIZE) {
            throw new IllegalArgumentException(
                    "A table declares " + rowCount + " rows and "
                    + columnCount + " columns, past the limit of " + MAX_LIST_SIZE);
        }

        DataColumns.Builder table = DataColumns.builder();
        for (int c = 0; c < columnCount; c++) {
            String name = atom(atoms, VarInts.read(in));
            DataType type = DataType.byId(in.readByte() & 0xFF);
            switch (type) {
                case INT -> {
                    int[] values = new int[rowCount];
                    for (int r = 0; r < rowCount; r++) {
                        values[r] = VarInts.readZigZag(in);
                    }
                    table.ints(name, values);
                }
                case LONG -> {
                    long[] values = new long[rowCount];
                    for (int r = 0; r < rowCount; r++) {
                        values[r] = VarInts.readZigZagLong(in);
                    }
                    table.longs(name, values);
                }
                case DOUBLE -> {
                    double[] values = new double[rowCount];
                    for (int r = 0; r < rowCount; r++) {
                        values[r] = in.readDouble();
                    }
                    table.doubles(name, values);
                }
                case STRING -> {
                    String[] values = new String[rowCount];
                    for (int r = 0; r < rowCount; r++) {
                        values[r] = atom(atoms, VarInts.read(in));
                    }
                    table.strings(name, values);
                }
                case BOOL -> {
                    boolean[] values = new boolean[rowCount];
                    for (int r = 0; r < rowCount; r++) {
                        values[r] = in.readByte() != 0;
                    }
                    table.booleans(name, values);
                }
                default -> throw new IllegalArgumentException(
                        "Column '" + name + "' declares " + type
                        + ", which is not a scalar column type");
            }
        }
        return table.build();
    }

    private static DataList readList(DataInputStream in, String[] atoms) throws IOException {
        DataType elementType = DataType.byId(in.readByte() & 0xFF);
        int size = VarInts.read(in);
        if (size > MAX_LIST_SIZE) {
            throw new IllegalArgumentException(
                    "A list declares " + size
                    + " elements, past the limit of " + MAX_LIST_SIZE);
        }

        DataList list = DataList.of(elementType);
        for (int i = 0; i < size; i++) {
            if (elementType == DataType.BOOL) {
                list.add(in.readByte() != 0);
            } else {
                list.add(readValue(in, elementType, 0, atoms));
            }
        }
        return list;
    }

    private static String atom(String[] atoms, int index) {
        if (index < 0 || index >= atoms.length) {
            throw new IllegalArgumentException(
                    "Atom index " + index + " is outside the table of "
                    + atoms.length + "; the data is malformed");
        }
        return atoms[index];
    }

    // ===============================================================
    // Presentation
    // ===============================================================

    @Override
    public String toString() {
        return "DataContainer" + entries().keySet();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DataContainer other)) return false;
        if (!entries().keySet().equals(other.entries().keySet())) return false;
        for (Map.Entry<String, Object> entry : entries().entrySet()) {
            if (!valuesEqual(entry.getValue(), other.entries().get(entry.getKey()))) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        return entries().keySet().hashCode();
    }

    /** Value equality that understands blobs, whose array identity is not their value. */
    static boolean valuesEqual(Object a, Object b) {
        if (a instanceof byte[] left && b instanceof byte[] right) {
            return Arrays.equals(left, right);
        }
        return Objects.equals(a, b);
    }

    /** The distinct atoms this container would write, for tests and tooling. */
    Set<String> atomsForTesting() {
        List<String> atoms = new ArrayList<>();
        collectAtoms(this, atoms, new LinkedHashMap<>());
        return new LinkedHashSet<>(atoms);
    }
}
