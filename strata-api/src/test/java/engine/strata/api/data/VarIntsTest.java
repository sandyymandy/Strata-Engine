package engine.strata.api.data;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// VarIntsTest
// ===============================================================

/**
 * Covers the variable-length integer encoding every stored structure is built on.
 *
 * <p>The boundary cases carry the weight here. A zig-zag encoding of a large
 * positive number sets the high bit and therefore looks negative as a signed
 * {@code int}, which is exactly the kind of thing that works for every value anyone
 * tries by hand and then corrupts a save the first time a real number goes through
 * it. Every extreme is pinned.
 */
final class VarIntsTest {

    private interface Writer {
        void write(DataOutputStream out) throws IOException;
    }

    private static byte[] encoded(Writer writer) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            writer.write(out);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
        return bytes.toByteArray();
    }

    private static DataInputStream reading(byte[] data) {
        return new DataInputStream(new ByteArrayInputStream(data));
    }

    // ===============================================================
    // Unsigned
    // ===============================================================

    @Test
    void unsignedValuesRoundTripAcrossTheWholeRange() throws IOException {
        int[] values = {0, 1, 127, 128, 300, 16383, 16384, 1 << 20, Integer.MAX_VALUE};
        for (int value : values) {
            byte[] data = encoded(out -> VarInts.write(out, value));
            assertEquals(value, VarInts.read(reading(data)), "value " + value);
            assertEquals(data.length, VarInts.sizeOf(value), "size of " + value);
        }
    }

    @Test
    void smallUnsignedValuesUseOneByte() {
        assertEquals(1, encoded(out -> VarInts.write(out, 0)).length);
        assertEquals(1, encoded(out -> VarInts.write(out, 127)).length);
        assertEquals(2, encoded(out -> VarInts.write(out, 128)).length);
    }

    @Test
    void aNegativeCountIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> encoded(out -> VarInts.write(out, -1)));
    }

    // ===============================================================
    // Signed
    // ===============================================================

    @Test
    void signedValuesRoundTripAcrossTheWholeRange() throws IOException {
        int[] values = {
                0, 1, -1, 63, -64, 40, -40, 1000, -1000,
                1 << 20, -(1 << 20),
                1 << 30, -(1 << 30),
                Integer.MAX_VALUE, Integer.MIN_VALUE,
        };
        for (int value : values) {
            byte[] data = encoded(out -> VarInts.writeZigZag(out, value));
            assertEquals(value, VarInts.readZigZag(reading(data)), "value " + value);
        }
    }

    @Test
    void smallSignedValuesStaySmallInBothDirections() {
        assertEquals(1, encoded(out -> VarInts.writeZigZag(out, 40)).length);
        assertEquals(1, encoded(out -> VarInts.writeZigZag(out, -40)).length,
                "zig-zag exists so a small negative does not occupy the full width");
        assertTrue(encoded(out -> VarInts.writeZigZag(out, Integer.MAX_VALUE)).length > 1);
    }

    @Test
    void signedLongsRoundTripAcrossTheWholeRange() throws IOException {
        long[] values = {
                0L, 1L, -1L, 1000L, -1000L,
                1L << 40, -(1L << 40),
                Long.MAX_VALUE, Long.MIN_VALUE,
        };
        for (long value : values) {
            byte[] data = encoded(out -> VarInts.writeZigZagLong(out, value));
            assertEquals(value, VarInts.readZigZagLong(reading(data)), "value " + value);
        }
    }

    @Test
    void smallLongsStaySmall() {
        assertEquals(1, encoded(out -> VarInts.writeZigZagLong(out, 5L)).length);
        assertEquals(1, encoded(out -> VarInts.writeZigZagLong(out, -5L)).length);
    }

    // ===============================================================
    // Malformed Input
    // ===============================================================

    @Test
    void anOverLongEncodingIsRefusedRatherThanAccumulated() {
        /*
         * Every byte marks continuation, so the value never terminates. Long enough
         * to outrun the ten-byte long bound as well as the five-byte int one, so both
         * fail on the bound rather than on running out of input.
         */
        byte[] runaway = new byte[12];
        java.util.Arrays.fill(runaway, (byte) 0x80);

        assertThrows(IllegalArgumentException.class, () -> VarInts.read(reading(runaway)));
        assertThrows(IllegalArgumentException.class, () -> VarInts.readZigZagLong(reading(runaway)));
    }

    @Test
    void aTruncatedEncodingFails() {
        byte[] truncated = {(byte) 0x80};
        assertThrows(IOException.class, () -> VarInts.read(reading(truncated)));
    }
}
