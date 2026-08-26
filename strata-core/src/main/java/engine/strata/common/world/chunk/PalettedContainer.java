package engine.strata.common.world.chunk;

import java.util.HashMap;
import java.util.Map;

// ===============================================================
// PalettedContainer
// ===============================================================

/**
 * A fixed-size volume of values stored as indices into a palette of the distinct
 * values actually present.
 *
 * <p>The chunk storage strategy. A chunk holds {@code 32768} voxels but almost
 * never {@code 32768} distinct block states &mdash; terrain typically uses a
 * handful. Storing a palette of those few values plus a narrow index per voxel
 * costs a fraction of storing a full-width value per voxel, and the width adapts
 * automatically as a chunk gains variety.
 *
 * <table>
 *   <caption>Cost per chunk by palette size</caption>
 *   <tr><th>Distinct values</th><th>Bits</th><th>Indices</th></tr>
 *   <tr><td>1</td><td>—</td><td><b>0</b> (uniform, no array)</td></tr>
 *   <tr><td>2</td><td>1</td><td>4 KiB</td></tr>
 *   <tr><td>≤ 4</td><td>2</td><td>8 KiB</td></tr>
 *   <tr><td>≤ 16</td><td>4</td><td>16 KiB</td></tr>
 *   <tr><td>≤ 256</td><td>8</td><td>32 KiB</td></tr>
 * </table>
 *
 * <p>A uniform container &mdash; every voxel the same, which describes all the
 * solid stone and empty air a 3D world is mostly made of &mdash; allocates no
 * index array at all and answers reads from a single field.
 *
 * <p>Not thread-safe. A chunk is written by one generator thread and read by the
 * mesher; the existing release protocol keeps those from overlapping destructively.
 */
final class PalettedContainer {

    /**
     * Palette size past which the linear reverse scan is replaced by a map.
     *
     * <p>Below this a scan wins outright: the entries sit in one or two cache lines
     * and the repeated values a generator writes are found in the first few slots.
     * Above it the scan starts to dominate writes, which matters because generation
     * writes every voxel of a chunk.
     */
    private static final int REVERSE_MAP_THRESHOLD = 8;

    private final int size;

    /** Palette index → value. Only the first {@link #paletteSize} entries are live. */
    private int[] palette;
    private int paletteSize;

    /** Value → palette index, populated only past {@link #REVERSE_MAP_THRESHOLD}. */
    private Map<Integer, Integer> reverse;

    /** Packed palette indices, or {@code null} while uniform. */
    private BitStorage storage;

    /** The value every voxel holds while {@link #storage} is {@code null}. */
    private int uniformValue;

    /**
     * @param size         how many values the container holds.
     * @param initialValue the value every position starts at.
     */
    PalettedContainer(int size, int initialValue) {
        this.size = size;
        this.uniformValue = initialValue;
        this.palette = new int[]{initialValue};
        this.paletteSize = 1;
    }

    // ===============================================================
    // Access
    // ===============================================================

    /**
     * @param index a position within the container.
     * @return the value stored there.
     */
    int get(int index) {
        if (storage == null) {
            return uniformValue;
        }
        return palette[storage.get(index)];
    }

    /**
     * Stores a value, expanding the palette and widening the indices if needed.
     *
     * @param index a position within the container.
     * @param value the value to store.
     */
    void set(int index, int value) {
        if (storage == null) {
            if (value == uniformValue) {
                return;
            }
            expandFromUniform();
        }

        /*
         * Resolve the palette index first and re-read the field afterwards. Written
         * as storage.set(index, indexOf(value)) this silently loses writes: Java
         * evaluates the target reference before the arguments, so a widening
         * performed inside indexOf would leave the write going to the discarded
         * narrow array.
         */
        int paletteIndex = indexOf(value);
        storage.set(index, paletteIndex);
    }

    /**
     * Sets every position to one value, dropping back to the uniform
     * representation and releasing the index array.
     *
     * @param value the value to fill with.
     */
    void fill(int value) {
        this.storage = null;
        this.reverse = null;
        this.uniformValue = value;
        this.palette = new int[]{value};
        this.paletteSize = 1;
    }

    // ===============================================================
    // Representation
    // ===============================================================

    /** @return {@code true} while every position holds the same value. */
    boolean isUniform() {
        return storage == null;
    }

    /**
     * @return the value every position holds.
     * @throws IllegalStateException if the container is not uniform.
     */
    int uniformValue() {
        if (storage != null) {
            throw new IllegalStateException(
                    "Container is not uniform; it holds "
                    + paletteSize + " distinct values");
        }
        return uniformValue;
    }

    /** @return the number of distinct values the palette currently holds. */
    int paletteSize() {
        return paletteSize;
    }

    /** @return the width of one packed index in bits, or {@code 0} while uniform. */
    int bitsPerEntry() {
        return storage == null ? 0 : storage.bitsPerEntry();
    }

    /**
     * Re-derives the uniform representation when the live values have collapsed
     * back to one.
     *
     * <p>Worth doing because a chunk that is dug out and refilled, or whose only
     * varied layer is removed, otherwise keeps paying for an index array it no
     * longer needs. Scans the whole volume, so callers should invoke it on edits
     * rather than on reads.
     *
     * @return {@code true} if the container collapsed.
     */
    boolean tryCollapse() {
        if (storage == null) {
            return false;
        }
        int first = get(0);
        for (int i = 1; i < size; i++) {
            if (get(i) != first) {
                return false;
            }
        }
        fill(first);
        return true;
    }

    /** @return the approximate heap footprint in bytes. */
    int byteSize() {
        int bytes = palette.length * Integer.BYTES;
        if (storage != null) {
            bytes += storage.byteSize();
        }
        return bytes;
    }

    // ===============================================================
    // Serialisation
    // ===============================================================

    /**
     * @return a copy of the live palette entries, in index order, for serialisation.
     *         Trimmed to {@link #paletteSize}, since the backing array is grown by
     *         doubling and its tail is stale.
     */
    int[] copyPalette() {
        int[] copy = new int[paletteSize];
        System.arraycopy(palette, 0, copy, 0, paletteSize);
        return copy;
    }

    /**
     * @return a copy of the packed indices, or {@code null} while uniform &mdash;
     *         which is the case a region file stores as a header flag and zero
     *         payload bytes.
     */
    long[] copyIndices() {
        return storage == null ? null : storage.copyData();
    }

    /**
     * Replaces the whole contents with a palette and packed indices read back from
     * storage.
     *
     * <p>The palette may legitimately contain duplicate values after a registry
     * remap collapses two saved states onto one live state. That costs a redundant
     * palette slot and nothing else &mdash; reads still resolve correctly, and the
     * next {@link #tryCollapse()} or edit tidies it up &mdash; so it is accepted
     * rather than rejected.
     *
     * @param newPalette   the palette, in index order.
     * @param bitsPerEntry the packed index width.
     * @param packed       the packed indices.
     * @throws IllegalArgumentException if the palette is empty, or the width cannot
     *                                  address every palette entry.
     */
    void load(int[] newPalette, int bitsPerEntry, long[] packed) {
        if (newPalette == null || newPalette.length == 0) {
            throw new IllegalArgumentException(
                    "A stored palette must hold at least one value");
        }

        BitStorage loaded = BitStorage.fromPacked(size, bitsPerEntry, packed);
        if (newPalette.length - 1 > loaded.maxValue()) {
            throw new IllegalArgumentException(
                    "A palette of " + newPalette.length
                    + " values cannot be addressed by " + bitsPerEntry + "-bit indices");
        }

        this.storage = loaded;
        this.palette = newPalette.clone();
        this.paletteSize = newPalette.length;
        this.reverse = null;
        if (paletteSize > REVERSE_MAP_THRESHOLD) {
            reverse = new HashMap<>(paletteSize * 2);
            for (int i = 0; i < paletteSize; i++) {
                reverse.put(palette[i], i);
            }
        }
    }

    // ===============================================================
    // Palette maintenance
    // ===============================================================

    /**
     * Moves off the uniform representation, allocating the narrowest index array
     * that can distinguish two values.
     */
    private void expandFromUniform() {
        storage = new BitStorage(size, 1);
        /*
         * Every index starts at zero, which already points at the uniform value now
         * occupying palette slot 0, so no fill pass is needed.
         */
    }

    /**
     * Returns the palette index for a value, adding it if absent.
     */
    private int indexOf(int value) {
        int existing = findExisting(value);
        if (existing >= 0) {
            return existing;
        }
        return addToPalette(value);
    }

    private int findExisting(int value) {
        if (reverse != null) {
            Integer index = reverse.get(value);
            return index == null ? -1 : index;
        }
        for (int i = 0; i < paletteSize; i++) {
            if (palette[i] == value) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Appends a value to the palette, growing the palette array and widening the
     * packed indices when the new size no longer fits.
     */
    private int addToPalette(int value) {
        if (paletteSize == palette.length) {
            int[] grown = new int[Math.max(2, palette.length * 2)];
            System.arraycopy(palette, 0, grown, 0, paletteSize);
            palette = grown;
        }

        int index = paletteSize++;
        palette[index] = value;

        if (reverse != null) {
            reverse.put(value, index);
        } else if (paletteSize > REVERSE_MAP_THRESHOLD) {
            reverse = new HashMap<>(paletteSize * 2);
            for (int i = 0; i < paletteSize; i++) {
                reverse.put(palette[i], i);
            }
        }

        if (index > storage.maxValue()) {
            storage = storage.widenTo(BitStorage.widthFor(bitsNeededFor(paletteSize)));
        }
        return index;
    }

    /**
     * @param distinctValues how many values must be addressable.
     * @return the minimum bits needed to index them.
     */
    private static int bitsNeededFor(int distinctValues) {
        return distinctValues <= 1 ? 1 : (32 - Integer.numberOfLeadingZeros(distinctValues - 1));
    }
}
