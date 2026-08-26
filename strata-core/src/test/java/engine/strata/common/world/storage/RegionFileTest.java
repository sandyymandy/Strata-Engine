package engine.strata.common.world.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// RegionFileTest
// ===============================================================

/**
 * Covers the 3D region container: the entry table, sector allocation, and the
 * zero-payload uniform case that carries most of an unbounded vertical world.
 *
 * <p>The sector-reuse assertion is written as a hard bound rather than an
 * observation. A region file that grows on every rewrite instead of reclaiming
 * freed sectors would not fail any round-trip test, and would quietly turn a
 * frequently-edited area into a file of unbounded size.
 */
final class RegionFileTest {

    @TempDir
    Path directory;

    private static byte[] payload(int length, long seed) {
        byte[] data = new byte[length];
        new Random(seed).nextBytes(data);
        return data;
    }

    // ===============================================================
    // Round Trips
    // ===============================================================

    @Test
    void aPayloadReadsBackExactlyAsWritten() throws IOException {
        RegionPos pos = new RegionPos(0, 0, 0);
        byte[] written = payload(9000, 42);

        try (RegionFile region = RegionFile.open(directory, pos)) {
            region.writePayload(7, written);
            assertTrue(region.contains(7));
            assertFalse(region.isUniform(7));
            assertArrayEquals(written, region.readPayload(7));
        }
    }

    @Test
    void aPayloadSurvivesClosingAndReopeningTheFile() throws IOException {
        RegionPos pos = new RegionPos(-1, 2, -3);
        byte[] written = payload(5000, 7);

        try (RegionFile region = RegionFile.open(directory, pos)) {
            region.writePayload(1234, written);
        }
        try (RegionFile reopened = RegionFile.open(directory, pos)) {
            assertArrayEquals(written, reopened.readPayload(1234));
        }
    }

    @Test
    void aUniformChunkCostsNoPayloadBytes() throws IOException {
        RegionPos pos = new RegionPos(0, 0, 0);

        try (RegionFile region = RegionFile.open(directory, pos)) {
            region.writeUniform(0, 12345);
            assertTrue(region.isUniform(0));
            assertEquals(12345, region.uniformStateId(0));
            assertNull(region.readPayload(0), "a uniform chunk has no payload to read");
        }

        /*
         * The whole point of the uniform flag: an air chunk must occupy the header
         * entry and nothing else. The file is the sector-0 header plus the eight
         * sectors of entry table, with no data sectors allocated at all.
         */
        long expectedBytes = 9L * RegionFile.SECTOR_BYTES;
        assertEquals(expectedBytes, Files.size(directory.resolve(pos.fileName())));
    }

    @Test
    void manyUniformChunksStillCostNoPayloadBytes() throws IOException {
        RegionPos pos = new RegionPos(0, 4, 0);

        try (RegionFile region = RegionFile.open(directory, pos)) {
            for (int index = 0; index < RegionPos.CHUNK_COUNT; index++) {
                region.writeUniform(index, index);
            }
        }
        assertEquals(9L * RegionFile.SECTOR_BYTES,
                Files.size(directory.resolve(pos.fileName())));

        try (RegionFile reopened = RegionFile.open(directory, pos)) {
            assertEquals(4095, reopened.uniformStateId(4095));
        }
    }

    @Test
    void anAbsentChunkReportsAbsentRatherThanEmpty() throws IOException {
        try (RegionFile region = RegionFile.open(directory, new RegionPos(0, 0, 0))) {
            assertFalse(region.contains(100));
            assertNull(region.readPayload(100));
        }
    }

    // ===============================================================
    // Rewriting
    // ===============================================================

    @Test
    void rewritingAChunkReplacesItAndReclaimsItsSectors() throws IOException {
        RegionPos pos = new RegionPos(0, 0, 0);

        try (RegionFile region = RegionFile.open(directory, pos)) {
            region.writePayload(0, payload(9000, 1));
            region.writePayload(0, payload(9000, 2));

            long afterTwoWrites = Files.size(directory.resolve(pos.fileName()));

            /*
             * Copy-on-write means a rewrite lands in free sectors before the old ones
             * are released, so the file reaches a steady state of two payload slots
             * and must not grow past it however many times the chunk is rewritten.
             */
            for (int rewrite = 0; rewrite < 20; rewrite++) {
                region.writePayload(0, payload(9000, rewrite + 3));
            }
            assertEquals(afterTwoWrites, Files.size(directory.resolve(pos.fileName())),
                    "rewrites must reuse freed sectors, not extend the file");
        }
    }

    @Test
    void aChunkCanShrinkToUniformAndBackAgain() throws IOException {
        RegionPos pos = new RegionPos(0, 0, 0);
        byte[] written = payload(3000, 11);

        try (RegionFile region = RegionFile.open(directory, pos)) {
            region.writePayload(5, written);
            region.writeUniform(5, 99);
            assertTrue(region.isUniform(5));
            assertNull(region.readPayload(5));

            region.writePayload(5, written);
            assertFalse(region.isUniform(5));
            assertArrayEquals(written, region.readPayload(5));
        }
    }

    @Test
    void removingAChunkClearsItsEntry() throws IOException {
        RegionPos pos = new RegionPos(0, 0, 0);

        try (RegionFile region = RegionFile.open(directory, pos)) {
            region.writePayload(3, payload(2000, 5));
            region.remove(3);
            assertFalse(region.contains(3));
        }
        try (RegionFile reopened = RegionFile.open(directory, pos)) {
            assertFalse(reopened.contains(3));
        }
    }

    // ===============================================================
    // Integrity
    // ===============================================================

    @Test
    void aFileThatIsNotARegionIsRefused() throws IOException {
        RegionPos pos = new RegionPos(0, 0, 0);
        Files.createDirectories(directory);
        Files.write(directory.resolve(pos.fileName()),
                "this is not a region file".getBytes(StandardCharsets.UTF_8));

        assertThrows(IOException.class, () -> RegionFile.open(directory, pos));
    }

    @Test
    void aRegionRenamedToAnotherCoordinateIsRefused() throws IOException {
        RegionPos original = new RegionPos(1, 2, 3);
        try (RegionFile region = RegionFile.open(directory, original)) {
            region.writeUniform(0, 1);
        }

        RegionPos impostor = new RegionPos(9, 9, 9);
        Files.move(directory.resolve(original.fileName()), directory.resolve(impostor.fileName()));

        assertThrows(IOException.class, () -> RegionFile.open(directory, impostor));
    }

    // ===============================================================
    // Indexing
    // ===============================================================

    @Test
    void everyChunkInARegionGetsItsOwnEntry() {
        boolean[] used = new boolean[RegionPos.CHUNK_COUNT];
        for (int x = 0; x < RegionPos.CHUNKS_PER_AXIS; x++) {
            for (int y = 0; y < RegionPos.CHUNKS_PER_AXIS; y++) {
                for (int z = 0; z < RegionPos.CHUNKS_PER_AXIS; z++) {
                    int index = RegionPos.chunkIndex(x, y, z);
                    assertFalse(used[index], "two chunks collided on entry " + index);
                    used[index] = true;
                }
            }
        }
    }

    @Test
    void negativeChunkCoordinatesLandInTheRegionBelow() {
        assertEquals(new RegionPos(-1, -1, -1), RegionPos.containing(-1, -1, -1));
        assertEquals(new RegionPos(-1, 0, 0), RegionPos.containing(-16, 0, 0));
        assertEquals(new RegionPos(-2, 0, 0), RegionPos.containing(-17, 0, 0));

        // Chunk -1 is the last chunk of region -1, not the first.
        assertEquals(RegionPos.chunkIndex(15, 0, 0), RegionPos.chunkIndex(-1, 0, 0));
    }

    @Test
    void aRegionNamesItsFileByCoordinate() {
        assertEquals("r.0.0.0.strregion", new RegionPos(0, 0, 0).fileName());
        assertEquals("r.-2.3.-4.strregion", new RegionPos(-2, 3, -4).fileName());
    }

    @Test
    void aFreshlyOpenedRegionIsUsable() throws IOException {
        try (RegionFile region = RegionFile.open(directory, new RegionPos(5, 5, 5))) {
            assertNotNull(region.pos());
            assertEquals(new RegionPos(5, 5, 5), region.pos());
        }
    }

    // ===============================================================
    // Compression
    // ===============================================================

    @Test
    void aCompressiblePayloadIsActuallyCompressed() {
        /*
         * Pins that Zstd is reached rather than silently skipped. The round-trip tests
         * above use random bytes, which do not compress, so they exercise the stored-
         * verbatim path and would still pass if the compressor were never called.
         */
        byte[] repetitive = new byte[16000];
        for (int i = 0; i < repetitive.length; i++) {
            repetitive[i] = (byte) (i % 7);
        }

        PayloadCodec.Compressed compressed = PayloadCodec.compress(repetitive);

        assertEquals(PayloadCodec.ZSTD, compressed.codec());
        assertTrue(compressed.data().length < repetitive.length / 4,
                "a highly repetitive payload should compress hard, got "
                        + compressed.data().length + " from " + repetitive.length);
        assertArrayEquals(repetitive, compressed.codec().decompress(compressed.data()));
    }

    @Test
    void anIncompressiblePayloadIsStoredVerbatim() {
        byte[] random = payload(8000, 1234);

        PayloadCodec.Compressed compressed = PayloadCodec.compress(random);

        assertEquals(PayloadCodec.NONE, compressed.codec(),
                "compressing random data would only add a header and a decode pass");
        assertArrayEquals(random, compressed.codec().decompress(compressed.data()));
    }

    @Test
    void aRetiredCodecIsNamedRatherThanMisread() {
        /*
         * The Deflate id stays claimed so a region from the window when it was the
         * fallback fails with a message that says so, instead of decoding as whatever
         * takes the id next.
         */
        assertEquals(PayloadCodec.RETIRED_DEFLATE, PayloadCodec.byId(1));
        assertThrows(IllegalArgumentException.class,
                () -> PayloadCodec.RETIRED_DEFLATE.decompress(new byte[]{0, 0, 0, 8, 1, 2}));
    }

    @Test
    void anUnknownCodecIdIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> PayloadCodec.byId(3));
    }
}
