package engine.strata.common.world.chunk;

// ===============================================================
// BitStorage
// ===============================================================

/**
 * A fixed-length array of small unsigned integers packed into {@code long}s.
 *
 * <p>The backing store for a chunk's palette indices. A chunk holds {@code 32768}
 * voxels, so the width of one entry is the single biggest factor in its memory
 * footprint: at four bits an entire chunk's indices occupy 16 KiB, against the
 * 192 KiB the previous {@code short[]}-plus-{@code int[]} pair could reach.
 *
 * <p>Entries never straddle a {@code long} boundary. Widths are restricted to
 * powers of two so the number of entries per long is also a power of two, which
 * turns the index arithmetic into shifts and masks rather than the integer
 * divisions a straddling layout would need on every read. The cost is that a
 * palette needing five bits pays for eight; the benefit is that the mesher's
 * per-voxel read stays a couple of instructions.
 */
final class BitStorage {

    /** Legal entry widths. Powers of two so entries divide a long evenly. */
    private static final int[] LEGAL_WIDTHS = {1, 2, 4, 8, 16, 32};

    private final long[] data;
    private final int size;
    private final int bitsPerEntry;
    private final int entriesPerLong;
    private final int indexShift;
    private final int offsetShift;
    private final long mask;

    /**
     * @param size         how many entries to hold.
     * @param bitsPerEntry entry width; must be 1, 2, 4, 8, 16 or 32.
     */
    BitStorage(int size, int bitsPerEntry) {
        if (size <= 0) {
            throw new IllegalArgumentException(
                    "Size must be positive, got " + size);
        }
        if (!isLegalWidth(bitsPerEntry)) {
            throw new IllegalArgumentException(
                    bitsPerEntry + " bits per entry is not supported; "
                    + "entries must be a power-of-two width so they divide a long evenly");
        }

        this.size = size;
        this.bitsPerEntry = bitsPerEntry;
        this.entriesPerLong = Long.SIZE / bitsPerEntry;
        this.indexShift = Integer.numberOfTrailingZeros(entriesPerLong);
        this.offsetShift = Integer.numberOfTrailingZeros(bitsPerEntry);
        this.mask = bitsPerEntry == Long.SIZE ? -1L : (1L << bitsPerEntry) - 1L;
        this.data = new long[(size + entriesPerLong - 1) / entriesPerLong];
    }

    /**
     * Wraps an already-packed backing array, for reading a store back off disk.
     *
     * <p>The array is taken by reference rather than copied: the caller is the
     * decoder, which built it for this purpose and drops its own reference
     * immediately. Length is validated so a truncated or over-long payload fails
     * here rather than as an out-of-bounds read during meshing.
     *
     * @param size         how many entries the store holds.
     * @param bitsPerEntry entry width; must be 1, 2, 4, 8, 16 or 32.
     * @param packed       the packed longs, exactly as {@link #copyData()} produces.
     * @return a store over that data.
     * @throws IllegalArgumentException if the array length does not match.
     */
    static BitStorage fromPacked(int size, int bitsPerEntry, long[] packed) {
        BitStorage storage = new BitStorage(size, bitsPerEntry);
        if (packed == null || packed.length != storage.data.length) {
            throw new IllegalArgumentException(
                    "Packed data for " + size + " entries at " + bitsPerEntry
                    + " bits needs " + storage.data.length + " longs, got "
                    + (packed == null ? "null" : packed.length));
        }
        System.arraycopy(packed, 0, storage.data, 0, packed.length);
        return storage;
    }

    /**
     * @return a copy of the packed backing array, for serialisation. Copied rather
     *         than exposed so a writer cannot mutate live chunk storage, and so the
     *         save thread can compress it while the chunk keeps being edited.
     */
    long[] copyData() {
        return data.clone();
    }

    /**
     * @param bits a candidate width.
     * @return {@code true} if entries of that width are supported.
     */
    static boolean isLegalWidth(int bits) {
        for (int legal : LEGAL_WIDTHS) {
            if (legal == bits) return true;
        }
        return false;
    }

    /**
     * Rounds a required width up to the next supported one.
     *
     * @param requiredBits the minimum bits needed.
     * @return the smallest supported width that fits.
     * @throws IllegalArgumentException if more than 32 bits are required.
     */
    static int widthFor(int requiredBits) {
        for (int legal : LEGAL_WIDTHS) {
            if (legal >= requiredBits) return legal;
        }
        throw new IllegalArgumentException(
                requiredBits + " bits per entry exceeds the 32-bit limit");
    }

    /**
     * Reads one entry.
     *
     * @param index the entry index.
     * @return the stored value.
     */
    int get(int index) {
        int longIndex = index >>> indexShift;
        int offset = (index & (entriesPerLong - 1)) << offsetShift;
        return (int) ((data[longIndex] >>> offset) & mask);
    }

    /**
     * Writes one entry.
     *
     * @param index the entry index.
     * @param value the value to store; must fit in {@link #bitsPerEntry()} bits.
     */
    void set(int index, int value) {
        int longIndex = index >>> indexShift;
        int offset = (index & (entriesPerLong - 1)) << offsetShift;
        data[longIndex] = (data[longIndex] & ~(mask << offset)) | ((value & mask) << offset);
    }

    /** @return the number of entries. */
    int size() {
        return size;
    }

    /** @return the width of one entry in bits. */
    int bitsPerEntry() {
        return bitsPerEntry;
    }

    /** @return the largest value one entry can hold. */
    int maxValue() {
        return (int) mask;
    }

    /** @return the heap footprint of the backing array in bytes. */
    int byteSize() {
        return data.length * Long.BYTES;
    }

    /**
     * Copies every entry into a wider store.
     *
     * @param newBitsPerEntry the wider entry width.
     * @return a new store holding the same values.
     */
    BitStorage widenTo(int newBitsPerEntry) {
        if (newBitsPerEntry <= bitsPerEntry) {
            throw new IllegalArgumentException(
                    "Cannot widen from " + bitsPerEntry
                    + " to " + newBitsPerEntry + " bits");
        }
        BitStorage widened = new BitStorage(size, newBitsPerEntry);
        for (int i = 0; i < size; i++) {
            widened.set(i, get(i));
        }
        return widened;
    }
}
