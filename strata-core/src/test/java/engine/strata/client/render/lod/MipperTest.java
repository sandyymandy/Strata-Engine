package engine.strata.client.render.lod;

import engine.strata.common.world.chunk.SectionPos;
import org.junit.jupiter.api.Test;

import java.util.function.IntUnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

// ===============================================================
// MipperTest
// ===============================================================

/**
 * Verifies the representative-selection rule (opacity, then frequency, then id)
 * and that a whole-section mip places each solid child in the correct octant of
 * the parent volume and elides an all-air result. Uses an injected opacity ranking
 * so the test needs no live block registry.
 *
 * <p>Block ids under test: {@code 0} = air; {@code 10} and {@code 30} are full
 * cubes (opacity 1); {@code 20} is a partial block (opacity 0).
 */
class MipperTest {

    private static final short AIR = 0;
    private static final IntUnaryOperator OPACITY = id -> (id == 10 || id == 30) ? 1 : 0;

    private static short[] group(int... ids) {
        short[] g = new short[8];
        for (int i = 0; i < ids.length; i++) {
            g[i] = (short) ids[i];
        }
        return g;
    }

    // ── Representative selection ────────────────────────────────────────────────

    @Test
    void allAirStaysAir() {
        assertEquals(AIR, Mipper.pickRepresentative(group(), AIR, OPACITY));
    }

    @Test
    void anyRealBlockBeatsAir() {
        assertEquals((short) 20, Mipper.pickRepresentative(group(20, 0, 0, 0, 0, 0, 0, 0), AIR, OPACITY));
    }

    @Test
    void higherOpacityWinsEvenWhenOutnumbered() {
        // One full cube against three partial blocks: the silhouette-preserving
        // full cube must still win, or distant terrain would dissolve.
        assertEquals((short) 10,
                Mipper.pickRepresentative(group(20, 20, 20, 10, 0, 0, 0, 0), AIR, OPACITY));
    }

    @Test
    void frequencyBreaksOpacityTies() {
        assertEquals((short) 30,
                Mipper.pickRepresentative(group(10, 10, 30, 30, 30, 0, 0, 0), AIR, OPACITY));
    }

    @Test
    void lowerIdBreaksFrequencyTies() {
        assertEquals((short) 10,
                Mipper.pickRepresentative(group(10, 10, 30, 30, 0, 0, 0, 0), AIR, OPACITY));
    }

    // ── Whole-section mipping ───────────────────────────────────────────────────

    @Test
    void allNullChildrenMipToNull() {
        Mipper mipper = new Mipper(AIR, OPACITY);
        assertNull(mipper.mipSection(new short[8][]));
    }

    @Test
    void solidChildLandsInItsOctant() {
        int s = SectionPos.SIZE;
        int area = s * s;
        short[] solid = new short[s * s * s];
        java.util.Arrays.fill(solid, (short) 10);

        // Only child slot 0 (the -x,-y,-z octant) is solid; the rest are air.
        short[][] children = new short[8][];
        children[0] = solid;

        Mipper mipper = new Mipper(AIR, OPACITY);
        short[] parent = mipper.mipSection(children);

        // Child slot 0 spans the lower half [0,16) of every parent axis.
        assertEquals((short) 10, parent[(0 * area) + (0 * s) + 0]);
        assertEquals((short) 10, parent[(15 * area) + (15 * s) + 15]);
        // Just past the octant boundary on X must be air (slot 1 was null).
        assertEquals(AIR, parent[(0 * area) + (0 * s) + 16]);
    }
}
