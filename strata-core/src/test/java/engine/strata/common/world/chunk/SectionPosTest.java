package engine.strata.common.world.chunk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

// ===============================================================
// SectionPosTest
// ===============================================================

/**
 * Verifies the packed section id round-trips (including negatives), the octree
 * parent/child navigation is a clean inverse, and the world-space extent scales
 * with level as the LOD pyramid requires.
 */
class SectionPosTest {

    @Test
    void packUnpackRoundTripsIncludingNegatives() {
        int[][] samples = {
                {0, 0, 0, 0},
                {4, 1, 2, 3},
                {2, -1, -1, -1},
                {3, -524288, 524287, -1},
                {1, 100000, -99999, 42},
        };
        for (int[] s : samples) {
            SectionPos p = new SectionPos(s[0], s[1], s[2], s[3]);
            SectionPos round = SectionPos.fromLong(p.toLong());
            assertEquals(p, round, "round-trip mismatch for " + p);
        }
    }

    @Test
    void childIsInverseOfParent() {
        SectionPos parent = new SectionPos(2, -3, 5, 7);
        for (int i = 0; i < 8; i++) {
            SectionPos child = parent.child(i);
            assertEquals(parent.level() - 1, child.level());
            assertEquals(i, child.childIndex(), "child index mismatch at slot " + i);
            assertEquals(parent, child.parent(), "parent of child " + i + " should be original");
        }
    }

    @Test
    void childIndexIsLowBitPerAxis() {
        // Slot 0 = (0,0,0), slot 7 = (1,1,1) relative to the parent's doubled coords.
        SectionPos parent = new SectionPos(1, 4, 6, 8);
        assertEquals(new SectionPos(0, 8, 12, 16), parent.child(0));
        assertEquals(new SectionPos(0, 9, 13, 17), parent.child(7));
        assertEquals(5, new SectionPos(0, 9, 12, 17).childIndex()); // x=1,z=1 -> 0b101
    }

    @Test
    void extentScalesWithLevel() {
        assertEquals(32, new SectionPos(0, 0, 0, 0).spanBlocks());
        assertEquals(64, new SectionPos(1, 0, 0, 0).spanBlocks());
        assertEquals(512, new SectionPos(4, 0, 0, 0).spanBlocks());

        SectionPos s = new SectionPos(2, 3, 0, -1); // span 128
        assertEquals(128, s.spanBlocks());
        assertEquals(4, s.voxelBlocks());
        assertEquals(3 * 128, s.originBlockX());
        assertEquals(-128, s.originBlockZ());
    }

    @Test
    void levelZeroSectionEqualsChunkCoordinate() {
        assertEquals(new SectionPos(0, 5, -2, 9), SectionPos.ofChunk(5, -2, 9));
    }

    @Test
    void rejectsOutOfRangeLevelAndNavigationAtBounds() {
        assertThrows(IllegalArgumentException.class, () -> new SectionPos(5, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new SectionPos(-1, 0, 0, 0));
        assertThrows(IllegalStateException.class, () -> new SectionPos(0, 0, 0, 0).child(0));
        assertThrows(IllegalStateException.class,
                () -> new SectionPos(SectionPos.MAX_LEVEL, 0, 0, 0).parent());
    }
}
