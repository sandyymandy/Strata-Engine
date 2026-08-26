package engine.strata.api.data;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

// ===============================================================
// VarInts
// ===============================================================

/**
 * Little-endian base-128 variable-length integers, seven payload bits per byte
 * with the high bit marking continuation.
 *
 * <p>Nearly every number the engine stores is small &mdash; a palette count of
 * four, a burn timer of forty, an atom index in the low hundreds &mdash; and
 * writing each as a fixed four bytes roughly doubles the structural cost of a
 * record for no benefit. Dense binary runs, such as a chunk's packed voxel
 * indices, are deliberately <em>not</em> encoded this way: a varint scheme only
 * inflates data that is already uniformly wide.
 *
 * <p>Signed values go through {@link #writeZigZag} rather than the plain form.
 * Two's-complement negatives set their high bits, so {@code -1} would otherwise
 * occupy the full five bytes; zig-zag folds the sign into the low bit so small
 * magnitudes stay small in both directions.
 *
 * <h2>Bounded decoding</h2>
 *
 * <p>Reading is capped at five bytes for an {@code int} and ten for a {@code long}.
 * An over-long varint is the classic way a malformed or hostile payload turns a
 * length prefix into an enormous allocation, so it is rejected rather than
 * accumulated. Everything read through this class is untrusted: a save file can be
 * edited or truncated, and a network frame arrives from someone else entirely.
 */
public final class VarInts {

    /** Ceiling of 32 bits at seven payload bits per byte. */
    private static final int MAX_INT_BYTES = 5;

    /** Ceiling of 64 bits at seven payload bits per byte. */
    private static final int MAX_LONG_BYTES = 10;

    private VarInts() {
    }

    // ===============================================================
    // Unsigned
    // ===============================================================

    /**
     * Writes a non-negative integer.
     *
     * @param out   the sink.
     * @param value the value; must not be negative.
     * @throws IOException              if the sink fails.
     * @throws IllegalArgumentException if the value is negative, which means the
     *                                  caller wanted {@link #writeZigZag} instead.
     */
    public static void write(DataOutput out, int value) throws IOException {
        if (value < 0) {
            throw new IllegalArgumentException(
                    value + " is negative; counts and indices are never "
                    + "negative, and a signed value belongs in writeZigZag");
        }
        writeRaw(out, value);
    }

    /**
     * Writes an {@code int} whose bits are already the value, treating it as
     * unsigned.
     *
     * <p>Separate from {@link #write} because a zig-zag encoding of a large positive
     * number legitimately sets the high bit and so looks negative as a signed
     * {@code int}. Routing that through the guarded form would reject exactly the
     * values it is meant to encode.
     */
    private static void writeRaw(DataOutput out, int bits) throws IOException {
        int remaining = bits;
        while ((remaining & ~0x7F) != 0) {
            out.writeByte((remaining & 0x7F) | 0x80);
            remaining >>>= 7;
        }
        out.writeByte(remaining);
    }

    /**
     * Reads a non-negative integer.
     *
     * @param in the source.
     * @return the decoded value.
     * @throws IOException              if the source fails or ends early.
     * @throws IllegalArgumentException if the encoding runs past its bound.
     */
    public static int read(DataInput in) throws IOException {
        int value = readRaw(in);
        if (value < 0) {
            throw new IllegalArgumentException(
                    "Decoded varint " + value + " is negative where a count "
                    + "or index was expected; the data is malformed");
        }
        return value;
    }

    /**
     * Reads an {@code int} without interpreting its sign, the counterpart to
     * {@link #writeRaw}.
     */
    private static int readRaw(DataInput in) throws IOException {
        int value = 0;
        for (int byteIndex = 0; byteIndex < MAX_INT_BYTES; byteIndex++) {
            int read = in.readByte() & 0xFF;
            value |= (read & 0x7F) << (byteIndex * 7);
            if ((read & 0x80) == 0) {
                return value;
            }
        }
        throw new IllegalArgumentException(
                "Varint runs past " + MAX_INT_BYTES + " bytes; the data is "
                + "malformed or truncated");
    }

    // ===============================================================
    // Signed
    // ===============================================================

    /**
     * Writes a signed integer, zig-zag encoded so small negatives stay short.
     *
     * @param out   the sink.
     * @param value any {@code int}.
     * @throws IOException if the sink fails.
     */
    public static void writeZigZag(DataOutput out, int value) throws IOException {
        writeRaw(out, (value << 1) ^ (value >> 31));
    }

    /**
     * Reads a zig-zag encoded signed integer.
     *
     * @param in the source.
     * @return the decoded value.
     * @throws IOException if the source fails or ends early.
     */
    public static int readZigZag(DataInput in) throws IOException {
        int encoded = readRaw(in);
        return (encoded >>> 1) ^ -(encoded & 1);
    }

    /**
     * Writes a signed long, zig-zag encoded.
     *
     * @param out   the sink.
     * @param value any {@code long}.
     * @throws IOException if the sink fails.
     */
    public static void writeZigZagLong(DataOutput out, long value) throws IOException {
        long remaining = (value << 1) ^ (value >> 63);
        while ((remaining & ~0x7FL) != 0) {
            out.writeByte((int) (remaining & 0x7F) | 0x80);
            remaining >>>= 7;
        }
        out.writeByte((int) remaining);
    }

    /**
     * Reads a zig-zag encoded signed long.
     *
     * @param in the source.
     * @return the decoded value.
     * @throws IOException              if the source fails or ends early.
     * @throws IllegalArgumentException if the encoding runs past its bound.
     */
    public static long readZigZagLong(DataInput in) throws IOException {
        long value = 0;
        for (int byteIndex = 0; byteIndex < MAX_LONG_BYTES; byteIndex++) {
            long read = in.readByte() & 0xFF;
            value |= (read & 0x7F) << (byteIndex * 7);
            if ((read & 0x80) == 0) {
                return (value >>> 1) ^ -(value & 1);
            }
        }
        throw new IllegalArgumentException(
                "Varlong runs past " + MAX_LONG_BYTES + " bytes; the data is "
                + "malformed or truncated");
    }

    // ===============================================================
    // Sizing
    // ===============================================================

    /**
     * @param value a non-negative integer.
     * @return how many bytes {@link #write} would emit for it.
     */
    public static int sizeOf(int value) {
        int size = 1;
        int remaining = value;
        while ((remaining & ~0x7F) != 0) {
            remaining >>>= 7;
            size++;
        }
        return size;
    }
}
