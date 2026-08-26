package engine.strata.common.world.chunk;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// PalettedStorageTest
// ===============================================================

/**
 * Covers {@link BitStorage} and {@link PalettedContainer}.
 *
 * <p>Packed bit manipulation corrupts silently when it is wrong &mdash; a
 * neighbouring entry is clobbered and the damage surfaces far from the cause, as
 * terrain that looks subtly wrong rather than as an exception. These tests
 * therefore check whole-array round-trips and neighbour preservation rather than
 * sampling a few indices.
 */
final class PalettedStorageTest {

    private static final int CHUNK_VOLUME = 32 * 32 * 32;

    // ===============================================================
    // BitStorage — widths
    // ===============================================================

    @Test
    void supportedWidthsArePowersOfTwoUpToThirtyTwo() {
        for (int bits : new int[]{1, 2, 4, 8, 16, 32}) {
            assertTrue(BitStorage.isLegalWidth(bits), bits + " must be supported");
        }
        for (int bits : new int[]{0, 3, 5, 6, 7, 9, 15, 33, 64}) {
            assertFalse(BitStorage.isLegalWidth(bits), bits + " must be rejected");
        }
    }

    @Test
    void widthForRoundsUpToTheNextSupportedWidth() {
        assertEquals(1, BitStorage.widthFor(1));
        assertEquals(2, BitStorage.widthFor(2));
        assertEquals(4, BitStorage.widthFor(3));
        assertEquals(4, BitStorage.widthFor(4));
        assertEquals(8, BitStorage.widthFor(5));
        assertEquals(16, BitStorage.widthFor(9));
        assertEquals(32, BitStorage.widthFor(17));
    }

    @Test
    void widthBeyondThirtyTwoBitsIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> BitStorage.widthFor(33));
    }

    @Test
    void illegalConstructionIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new BitStorage(0, 4));
        assertThrows(IllegalArgumentException.class, () -> new BitStorage(-1, 4));
        assertThrows(IllegalArgumentException.class, () -> new BitStorage(16, 5));
    }

    // ===============================================================
    // BitStorage — correctness
    // ===============================================================

    @Test
    void everyEntryRoundTripsAtEveryWidth() {
        for (int bits : new int[]{1, 2, 4, 8, 16}) {
            BitStorage storage = new BitStorage(1000, bits);
            int maxValue = storage.maxValue();
            int[] expected = new int[1000];

            Random random = new Random(bits * 7919L);
            for (int i = 0; i < 1000; i++) {
                expected[i] = random.nextInt(maxValue + 1);
                storage.set(i, expected[i]);
            }

            int[] actual = new int[1000];
            for (int i = 0; i < 1000; i++) {
                actual[i] = storage.get(i);
            }
            assertArrayEquals(expected, actual, "round-trip failed at " + bits + " bits");
        }
    }

    @Test
    void writingOneEntryLeavesItsNeighboursIntact() {
        for (int bits : new int[]{1, 2, 4, 8, 16}) {
            BitStorage storage = new BitStorage(256, bits);
            int max = storage.maxValue();

            for (int i = 0; i < 256; i++) {
                storage.set(i, max);
            }
            /* Clear a single entry in the middle of a long. */
            storage.set(100, 0);

            for (int i = 0; i < 256; i++) {
                int expected = i == 100 ? 0 : max;
                assertEquals(expected, storage.get(i),
                        "entry " + i + " was disturbed at " + bits + " bits");
            }
        }
    }

    @Test
    void entriesStartZeroed() {
        BitStorage storage = new BitStorage(128, 8);
        for (int i = 0; i < 128; i++) {
            assertEquals(0, storage.get(i));
        }
    }

    @Test
    void overwritingReplacesRatherThanAccumulates() {
        BitStorage storage = new BitStorage(64, 8);
        storage.set(5, 200);
        storage.set(5, 3);
        assertEquals(3, storage.get(5), "a second write must replace, not OR together");
    }

    @Test
    void maxValueMatchesTheWidth() {
        assertEquals(1, new BitStorage(8, 1).maxValue());
        assertEquals(3, new BitStorage(8, 2).maxValue());
        assertEquals(15, new BitStorage(8, 4).maxValue());
        assertEquals(255, new BitStorage(8, 8).maxValue());
        assertEquals(65535, new BitStorage(8, 16).maxValue());
    }

    @Test
    void chunkSizedStorageUsesTheExpectedMemory() {
        assertEquals(4 * 1024, new BitStorage(CHUNK_VOLUME, 1).byteSize());
        assertEquals(8 * 1024, new BitStorage(CHUNK_VOLUME, 2).byteSize());
        assertEquals(16 * 1024, new BitStorage(CHUNK_VOLUME, 4).byteSize());
        assertEquals(32 * 1024, new BitStorage(CHUNK_VOLUME, 8).byteSize());
    }

    @Test
    void wideningPreservesEveryValue() {
        BitStorage narrow = new BitStorage(500, 4);
        for (int i = 0; i < 500; i++) {
            narrow.set(i, i % 16);
        }

        BitStorage wide = narrow.widenTo(8);

        assertEquals(8, wide.bitsPerEntry());
        assertEquals(500, wide.size());
        for (int i = 0; i < 500; i++) {
            assertEquals(i % 16, wide.get(i), "value lost at index " + i + " when widening");
        }
    }

    @Test
    void wideningToANarrowerWidthIsRejected() {
        BitStorage storage = new BitStorage(64, 8);
        assertThrows(IllegalArgumentException.class, () -> storage.widenTo(4));
        assertThrows(IllegalArgumentException.class, () -> storage.widenTo(8));
    }

    // ===============================================================
    // PalettedContainer — uniform representation
    // ===============================================================

    @Test
    void aFreshContainerIsUniformAndAllocatesNoIndices() {
        PalettedContainer container = new PalettedContainer(CHUNK_VOLUME, 7);

        assertTrue(container.isUniform());
        assertEquals(7, container.uniformValue());
        assertEquals(0, container.bitsPerEntry(), "a uniform container must allocate no indices");
        assertEquals(1, container.paletteSize());

        for (int i = 0; i < CHUNK_VOLUME; i += 997) {
            assertEquals(7, container.get(i));
        }
    }

    @Test
    void writingTheUniformValueKeepsTheContainerUniform() {
        PalettedContainer container = new PalettedContainer(64, 3);
        container.set(10, 3);
        assertTrue(container.isUniform(), "writing the value already everywhere must not expand");
    }

    @Test
    void readingTheUniformValueOfAVariedContainerIsRejected() {
        PalettedContainer container = new PalettedContainer(64, 1);
        container.set(0, 2);
        assertThrows(IllegalStateException.class, container::uniformValue);
    }

    @Test
    void firstDifferingWriteExpandsToOneBit() {
        PalettedContainer container = new PalettedContainer(CHUNK_VOLUME, 0);
        container.set(5, 1);

        assertFalse(container.isUniform());
        assertEquals(1, container.bitsPerEntry(), "two values need only one bit");
        assertEquals(2, container.paletteSize());
        assertEquals(1, container.get(5));
        assertEquals(0, container.get(4), "untouched positions must keep the original value");
    }

    // ===============================================================
    // PalettedContainer — growth
    // ===============================================================

    @Test
    void indexWidthGrowsOnlyAsThePaletteDemands() {
        PalettedContainer container = new PalettedContainer(CHUNK_VOLUME, 0);

        container.set(0, 1);
        assertEquals(1, container.bitsPerEntry());

        container.set(1, 2);
        assertEquals(2, container.bitsPerEntry(), "3 values need 2 bits");

        for (int value = 3; value < 16; value++) {
            container.set(value, value);
        }
        assertEquals(4, container.bitsPerEntry(), "16 values need 4 bits");

        container.set(100, 999);
        assertEquals(8, container.bitsPerEntry(), "17 values need the next width up");
    }

    @Test
    void valuesSurviveEveryWidening() {
        PalettedContainer container = new PalettedContainer(2000, 0);

        for (int i = 0; i < 2000; i++) {
            container.set(i, i % 300);
        }
        for (int i = 0; i < 2000; i++) {
            assertEquals(i % 300, container.get(i),
                    "value at " + i + " was lost across a widening");
        }
        assertEquals(300, container.paletteSize());
    }

    @Test
    void paletteGrowsPastTheReverseMapThreshold() {
        /* The reverse lookup switches from a scan to a map at 8 entries. */
        PalettedContainer container = new PalettedContainer(500, 0);
        for (int i = 0; i < 400; i++) {
            container.set(i, i);
        }
        assertEquals(400, container.paletteSize());
        for (int i = 0; i < 400; i++) {
            assertEquals(i, container.get(i), "value lost across the map switchover at " + i);
        }
    }

    @Test
    void repeatedValuesReuseOnePaletteEntry() {
        PalettedContainer container = new PalettedContainer(1000, 0);
        for (int i = 0; i < 1000; i++) {
            container.set(i, i % 3);
        }
        assertEquals(3, container.paletteSize(),
                "a repeated value must not add a palette entry each time");
    }

    // ===============================================================
    // PalettedContainer — collapse and fill
    // ===============================================================

    @Test
    void fillReturnsToTheUniformRepresentation() {
        PalettedContainer container = new PalettedContainer(CHUNK_VOLUME, 0);
        for (int i = 0; i < 100; i++) {
            container.set(i, i);
        }
        assertFalse(container.isUniform());

        container.fill(42);

        assertTrue(container.isUniform());
        assertEquals(42, container.uniformValue());
        assertEquals(0, container.bitsPerEntry(), "fill must release the index array");
        assertEquals(42, container.get(0));
        assertEquals(42, container.get(CHUNK_VOLUME - 1));
    }

    @Test
    void collapseDetectsWhenVarietyIsGone() {
        PalettedContainer container = new PalettedContainer(256, 5);
        container.set(10, 9);
        assertFalse(container.isUniform());

        assertFalse(container.tryCollapse(), "still varied, so it must not collapse");

        container.set(10, 5);
        assertTrue(container.tryCollapse(), "variety is gone, so it must collapse");
        assertTrue(container.isUniform());
        assertEquals(5, container.uniformValue());
        assertEquals(0, container.bitsPerEntry());
    }

    @Test
    void collapsingAnAlreadyUniformContainerIsANoOp() {
        PalettedContainer container = new PalettedContainer(64, 1);
        assertFalse(container.tryCollapse());
        assertTrue(container.isUniform());
    }

    // ===============================================================
    // Memory
    // ===============================================================

    @Test
    void aUniformChunkCostsAlmostNothing() {
        PalettedContainer container = new PalettedContainer(CHUNK_VOLUME, 0);
        assertTrue(container.byteSize() < 64,
                "an all-air chunk must not allocate a voxel array, got "
                        + container.byteSize() + " bytes");
    }

    @Test
    void aTypicalTerrainChunkFitsInSixteenKilobytes() {
        PalettedContainer container = new PalettedContainer(CHUNK_VOLUME, 0);

        /* Stone, dirt, grass, air and a few extras — a realistic terrain mix. */
        Random random = new Random(1234);
        for (int i = 0; i < CHUNK_VOLUME; i++) {
            container.set(i, random.nextInt(10));
        }

        assertEquals(4, container.bitsPerEntry());
        assertTrue(container.byteSize() <= 16 * 1024 + 128,
                "a 10-state chunk must fit in ~16 KiB, got " + container.byteSize() + " bytes");
    }
}
