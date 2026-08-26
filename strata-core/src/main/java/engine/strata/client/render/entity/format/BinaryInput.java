package engine.strata.client.render.entity.format;

import engine.strata.common.util.Vec3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

// ===============================================================
// BinaryInput
// ===============================================================

/**
 * A little-endian cursor over a byte array, with every read bounds-checked.
 *
 * <p>The Strata entity formats are written by a JavaScript {@code DataView} with
 * {@code littleEndian = true} on every call, so this reads little-endian
 * throughout. {@link ByteBuffer} defaults to big-endian, which is the kind of
 * mismatch that produces plausible-looking nonsense rather than an error, so the
 * order is set once here and nowhere else has to remember.
 *
 * <p>Every read is checked against the remaining length and reports the field it
 * was reading when it ran out. A {@link java.nio.BufferUnderflowException} says
 * only that a file ended; "ran out reading mesh vertex 412 of 900" says which
 * file is truncated and roughly where, which is the difference between a
 * five-minute diagnosis and an afternoon.
 *
 * <p>Not thread-safe, and not meant to be: a parse is a single pass on one
 * thread that ends with an immutable result.
 */
final class BinaryInput {

    private final ByteBuffer buffer;
    private final String source;

    /**
     * @param bytes  the complete file contents.
     * @param source the file's name or path, quoted in every error message.
     */
    BinaryInput(byte[] bytes, String source) {
        this.buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        this.source = source;
    }

    // ===============================================================
    // Scalars
    // ===============================================================

    int u8(String what) {
        require(1, what);
        return buffer.get() & 0xFF;
    }

    int u16(String what) {
        require(2, what);
        return buffer.getShort() & 0xFFFF;
    }

    int i16(String what) {
        require(2, what);
        return buffer.getShort();
    }

    /**
     * Reads a 32-bit unsigned value into an {@code int}.
     *
     * <p>Counts in these formats are vertex and face totals, which cannot
     * legitimately reach 2^31 &mdash; a model that large would not fit in memory
     * before it finished parsing. A value that reads as negative is therefore a
     * corrupt file rather than a large one, and is reported as such instead of
     * being carried forward as a negative length.
     */
    int u32(String what) {
        require(4, what);
        int value = buffer.getInt();
        if (value < 0) {
            throw fail("read an implausible " + what + " (" + Integer.toUnsignedString(value)
                    + "); the file is corrupt");
        }
        return value;
    }

    /**
     * Reads 32 bits as a bit pattern, with no plausibility check.
     *
     * <p>{@link #u32} exists for counts, and refuses a value with the high bit set
     * because a count that large is a corrupt length rather than a big model. A
     * hash is not a count: half of all fingerprints have that bit set, and running
     * one through {@code u32} rejects every second file for being too large to fit
     * in memory.
     */
    int bits32(String what) {
        require(4, what);
        return buffer.getInt();
    }

    float f32(String what) {
        require(4, what);
        return buffer.getFloat();
    }

    Vec3f vec3(String what) {
        require(12, what);
        return new Vec3f(buffer.getFloat(), buffer.getFloat(), buffer.getFloat());
    }

    // ===============================================================
    // Bulk and text
    // ===============================================================

    /**
     * Reads {@code count} consecutive triples into one flat array.
     *
     * <p>Flat rather than an array of vectors because this is the bulk of a
     * model: a humanoid mesh is thousands of positions, and an object per
     * position is thousands of allocations that the baker immediately reads once
     * and discards.
     */
    float[] vec3Array(int count, String what) {
        require((long) count * 12, what);
        float[] out = new float[count * 3];
        buffer.asFloatBuffer().get(out, 0, out.length);
        buffer.position(buffer.position() + out.length * Float.BYTES);
        return out;
    }

    /** Reads a {@code uint16}-length-prefixed UTF-8 string. */
    String string(String what) {
        int length = u16("length of " + what);
        require(length, what);
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * Reads a fixed-width ASCII field, stopping at the first NUL.
     *
     * <p>Used only for the four-byte magic, which the writer pads with zeroes.
     */
    String fixedString(int length, String what) {
        require(length, what);
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        int end = 0;
        while (end < bytes.length && bytes[end] != 0) {
            end++;
        }
        return new String(bytes, 0, end, StandardCharsets.US_ASCII);
    }

    void skip(int count, String what) {
        require(count, what);
        buffer.position(buffer.position() + count);
    }

    // ===============================================================
    // Guards
    // ===============================================================

    /**
     * Rejects a declared count that could not fit in the bytes that remain.
     *
     * <p>A corrupt length field is the one input that turns a parse into an
     * out-of-memory kill: a file claiming four million faces allocates the list
     * before it discovers there are three bytes left. Checking the claim against
     * what is actually there costs one comparison and removes that entirely.
     *
     * @param count        the count just read.
     * @param bytesPerItem the smallest a single item can be.
     * @param what         the collection being sized, for the message.
     * @return {@code count}, when it is plausible.
     */
    int plausibleCount(int count, int bytesPerItem, String what) {
        long needed = (long) count * bytesPerItem;
        if (needed > buffer.remaining()) {
            throw fail("declares " + count + " " + what + " needing at least " + needed
                    + " bytes, but only " + buffer.remaining() + " remain; the file is truncated"
                    + " or not the format it claims");
        }
        return count;
    }

    int remaining() {
        return buffer.remaining();
    }

    int position() {
        return buffer.position();
    }

    private void require(long count, String what) {
        if (buffer.remaining() < count) {
            throw fail("ran out of bytes reading " + what + " at offset " + buffer.position()
                    + "; wanted " + count + " but " + buffer.remaining() + " remain");
        }
    }

    EntityModelFormatException fail(String message) {
        return new EntityModelFormatException("\"" + source + "\" " + message);
    }
}
