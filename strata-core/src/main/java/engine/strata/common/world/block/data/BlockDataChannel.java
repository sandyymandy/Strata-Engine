package engine.strata.common.world.block.data;

import engine.strata.api.data.DataCodec;
import engine.strata.api.data.DataColumns;
import engine.strata.api.data.DataContainer;
import engine.strata.api.data.DataList;
import engine.strata.api.data.DataType;
import engine.strata.common.world.chunk.Chunk;

import java.util.Arrays;

// ===============================================================
// BlockDataChannel
// ===============================================================

/**
 * The unbounded data for one kind of block within one chunk, stored as a sorted
 * column of positions alongside a parallel column of rows.
 *
 * <p>Most "complex" blocks need no per-placement data at all &mdash; a conveyor is
 * a facing property and shared behaviour, a door is two properties &mdash; and the
 * few that do are rare per chunk. A map from position to a heap object would spend
 * an object header and a map entry on every placement to serve a handful of them,
 * and would put a hash lookup on paths that should be a branch.
 *
 * <p>So positions live in a sorted {@code int[]} and rows in a parallel array.
 * Lookup is a binary search: for the realistic occupancy of a chunk &mdash; a few
 * to a few dozen &mdash; that is four to six steps across one or two cache lines,
 * which beats hashing outright at those counts. Insert and remove are array shifts,
 * which at those counts also beat any structure that avoids them. Iteration is a
 * linear walk of a dense array, which is what makes ticking every hopper in a chunk
 * cheap.
 *
 * <p>Above all, a chunk with no data-holding blocks allocates nothing. A sparse
 * {@code int[32768]} index would cost 128 KiB per chunk per channel; this costs
 * bytes proportional to actual occupancy.
 *
 * <p>Not thread-safe, and held per chunk, so it inherits whatever guarantees the
 * chunk itself has.
 */
public final class BlockDataChannel {

    /** Bits per axis in a packed local position. Chunks are 32 blocks on a side. */
    private static final int AXIS_BITS = 5;
    private static final int AXIS_MASK = (1 << AXIS_BITS) - 1;

    /**
     * The stored shape of a channel, so a later revision can be told from this one.
     *
     * <p>Stamped into every container the codec writes, and read back through
     * {@link DataContainer#codecVersion()}. It does nothing at version 1 by design: the
     * hook has to be in place <em>before</em> the shape changes, because a decoder that
     * ignored the stamp cannot be taught to respect it once the data is already written.
     *
     * <p>A decoder added later must treat {@code 0} as this version. Channels written
     * before the stamp existed carry no key, and {@code codecVersion()} answers zero for
     * them &mdash; the same allowance the authored formats make for a missing field.
     */
    private static final int SHAPE_VERSION = 1;

    /** Column name for the position key when serialised. */
    private static final String POSITION_COLUMN = "pos";

    /** Field holding the parallel row data when serialised. */
    private static final String ROWS_KEY = "rows";

    private static final int INITIAL_CAPACITY = 4;

    /** Sorted packed local positions. Only the first {@link #size} entries are live. */
    private int[] positions = new int[INITIAL_CAPACITY];

    /** Row data, parallel to {@link #positions}. */
    private DataContainer[] rows = new DataContainer[INITIAL_CAPACITY];

    private int size = 0;

    // ===============================================================
    // Position Packing
    // ===============================================================

    /**
     * Packs chunk-local coordinates into a sortable key.
     *
     * <p>Fifteen bits, {@code x | y<<5 | z<<10}, so a whole chunk's addressable
     * space fits in the low half of an {@code int} and the encoded column stays one
     * or two varint bytes per entry.
     *
     * @param x local X (0-31).
     * @param y local Y (0-31).
     * @param z local Z (0-31).
     * @return the packed position.
     */
    public static int pack(int x, int y, int z) {
        if (x < 0 || x >= Chunk.SIZE || y < 0 || y >= Chunk.SIZE || z < 0 || z >= Chunk.SIZE) {
            throw new IllegalArgumentException(
                    "[" + x + ", " + y + ", " + z
                    + "] is outside a chunk's " + Chunk.SIZE + " cube");
        }
        return x | (y << AXIS_BITS) | (z << (AXIS_BITS * 2));
    }

    /** @param packed a packed position. @return its local X. */
    public static int unpackX(int packed) {
        return packed & AXIS_MASK;
    }

    /** @param packed a packed position. @return its local Y. */
    public static int unpackY(int packed) {
        return (packed >> AXIS_BITS) & AXIS_MASK;
    }

    /** @param packed a packed position. @return its local Z. */
    public static int unpackZ(int packed) {
        return (packed >> (AXIS_BITS * 2)) & AXIS_MASK;
    }

    // ===============================================================
    // Access
    // ===============================================================

    /**
     * @param packed a packed local position.
     * @return the data stored there, or {@code null} if that block holds none.
     */
    public DataContainer get(int packed) {
        int index = Arrays.binarySearch(positions, 0, size, packed);
        return index < 0 ? null : rows[index];
    }

    /**
     * @param x local X.
     * @param y local Y.
     * @param z local Z.
     * @return the data stored there, or {@code null}.
     */
    public DataContainer get(int x, int y, int z) {
        return get(pack(x, y, z));
    }

    /**
     * Returns the data at a position, creating an empty container if absent.
     *
     * @param packed a packed local position.
     * @return the live container.
     */
    public DataContainer getOrCreate(int packed) {
        int index = Arrays.binarySearch(positions, 0, size, packed);
        if (index >= 0) {
            return rows[index];
        }
        DataContainer created = DataContainer.create();
        insert(-(index + 1), packed, created);
        return created;
    }

    /**
     * Stores data at a position, replacing anything already there.
     *
     * @param packed a packed local position.
     * @param data   the data to store.
     */
    public void put(int packed, DataContainer data) {
        if (data == null) {
            remove(packed);
            return;
        }
        int index = Arrays.binarySearch(positions, 0, size, packed);
        if (index >= 0) {
            rows[index] = data;
        } else {
            insert(-(index + 1), packed, data);
        }
    }

    /**
     * Removes the data at a position.
     *
     * @param packed a packed local position.
     * @return {@code true} if anything was there.
     */
    public boolean remove(int packed) {
        int index = Arrays.binarySearch(positions, 0, size, packed);
        if (index < 0) {
            return false;
        }
        int trailing = size - index - 1;
        System.arraycopy(positions, index + 1, positions, index, trailing);
        System.arraycopy(rows, index + 1, rows, index, trailing);
        size--;
        rows[size] = null;
        return true;
    }

    private void insert(int index, int packed, DataContainer data) {
        if (size == positions.length) {
            int grown = Math.max(INITIAL_CAPACITY, positions.length * 2);
            positions = Arrays.copyOf(positions, grown);
            rows = Arrays.copyOf(rows, grown);
        }
        int trailing = size - index;
        System.arraycopy(positions, index, positions, index + 1, trailing);
        System.arraycopy(rows, index, rows, index + 1, trailing);
        positions[index] = packed;
        rows[index] = data;
        size++;
    }

    // ===============================================================
    // Iteration
    // ===============================================================

    /** @return how many blocks in this chunk hold data on this channel. */
    public int size() {
        return size;
    }

    /** @return {@code true} if no block does. */
    public boolean isEmpty() {
        return size == 0;
    }

    /**
     * @param index a slot from {@code 0} to {@link #size()}.
     * @return the packed position at that slot, in ascending order.
     */
    public int positionAt(int index) {
        requireInRange(index);
        return positions[index];
    }

    /**
     * @param index a slot from {@code 0} to {@link #size()}.
     * @return the row at that slot.
     */
    public DataContainer rowAt(int index) {
        requireInRange(index);
        return rows[index];
    }

    private void requireInRange(int index) {
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException(
                    "Slot " + index + " is outside the " + size
                    + " entries this channel holds");
        }
    }

    // ===============================================================
    // Serialisation
    // ===============================================================

    /**
     * The channel's stored form, stamped with {@link #SHAPE_VERSION}.
     *
     * <p>Positions go out as a single-column {@link DataColumns} table rather than as a
     * field on every row. That is the case column-major storage is built for: a run of
     * ascending small integers costs one or two varint bytes each and compresses hard,
     * where naming a position inside every row would spend an entry header and a key index
     * per block.
     *
     * <p>Decoding throws {@link IllegalArgumentException} if the positions and rows do not
     * correspond, or if the positions are not strictly ascending.
     */
    public static final DataCodec<BlockDataChannel> CODEC = DataCodec.of(
            SHAPE_VERSION,
            BlockDataChannel::write,
            BlockDataChannel::read);

    private static void write(BlockDataChannel channel, DataContainer out) {
        int[] packed = Arrays.copyOf(channel.positions, channel.size);
        /*
         * Rows are copied, not shared. The result is handed to the save thread and
         * compressed later, while the live rows keep being edited by gameplay; a shared
         * reference would let a chest's contents change halfway through being written.
         */
        DataList rowList = DataList.of(DataType.COMPOUND);
        for (int i = 0; i < channel.size; i++) {
            rowList.add(channel.rows[i].copy());
        }

        out.putColumns(POSITION_COLUMN, DataColumns.builder().ints(POSITION_COLUMN, packed).build())
                .putList(ROWS_KEY, rowList);
    }

    private static BlockDataChannel read(DataContainer data) {
        int[] packed = data.getColumns(POSITION_COLUMN).ints(POSITION_COLUMN);
        DataList rowList = data.getList(ROWS_KEY);

        if (packed.length != rowList.size()) {
            throw new IllegalArgumentException(
                    packed.length + " positions but "
                    + rowList.size() + " rows; the channel is corrupt");
        }

        BlockDataChannel channel = new BlockDataChannel();
        channel.positions = packed.length == 0 ? new int[INITIAL_CAPACITY] : packed;
        channel.rows = new DataContainer[channel.positions.length];
        channel.size = packed.length;
        for (int i = 0; i < packed.length; i++) {
            channel.rows[i] = rowList.getCompound(i);
            if (i > 0 && packed[i] <= packed[i - 1]) {
                throw new IllegalArgumentException(
                        "Positions are not strictly ascending at slot "
                        + i + "; binary search would silently miss entries");
            }
        }
        return channel;
    }

    @Override
    public String toString() {
        return "BlockDataChannel[" + size + " entries]";
    }
}
