package engine.helios.rendering.rendering.frame;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// BonePaletteTest
// ===============================================================

/**
 * The palette the skinned shader indexes.
 *
 * <p>The interesting assertion is the last one: a slot holds the matrix's
 * <em>rows</em>, not its columns, because that is what makes a slot 48 bytes
 * rather than 64. Written the other way round the palette still fills, still
 * reserves correctly, and transforms every vertex by the transpose of the
 * intended matrix &mdash; so it is checked here by reproducing the multiply the
 * shader performs.
 */
final class BonePaletteTest {

    private static final float TOLERANCE = 1.0e-5f;

    @Test
    void reservationsAreContiguousAndDoNotOverlap() {
        BonePalette palette = new BonePalette();

        assertEquals(0, palette.reserve(4));
        assertEquals(4, palette.reserve(3));
        assertEquals(7, palette.reserve(1));
        assertEquals(8, palette.size());
    }

    @Test
    void anEntityThatWouldOverrunIsRefusedRatherThanTruncated() {
        BonePalette palette = new BonePalette();
        palette.reserve(BonePalette.MAX_BONES - 2);

        assertEquals(-1, palette.reserve(3), "the run does not fit");
        assertEquals(BonePalette.MAX_BONES - 2, palette.size(),
                "a refused reservation consumes nothing");
        assertEquals(BonePalette.MAX_BONES - 2, palette.reserve(2), "one that fits still does");
    }

    @Test
    void resetHandsTheSameSlotsBackToTheNextFrame() {
        BonePalette palette = new BonePalette();
        palette.reserve(60);
        palette.reset();

        assertEquals(0, palette.reserve(60));
        assertEquals(60, palette.size());
    }

    @Test
    void aSlotHoldsTwelveFloatsAtItsOwnOffset() {
        BonePalette palette = new BonePalette();
        int base = palette.reserve(2);
        palette.set(base, new Matrix4f().translation(1.0f, 2.0f, 3.0f));
        palette.set(base + 1, new Matrix4f().translation(4.0f, 5.0f, 6.0f));

        float[] floats = palette.floats();
        assertEquals(1.0f, floats[3], TOLERANCE, "first slot's translation x");
        assertEquals(4.0f, floats[BonePalette.FLOATS_PER_BONE + 3], TOLERANCE,
                "second slot's translation x");
        assertEquals(48, BonePalette.BYTES_PER_BONE);
    }

    @Test
    void aSlotHoldsRowsSoTheShadersMultiplyReproducesTheMatrix() {
        Matrix4f bone = new Matrix4f()
                .translation(0.5f, -1.25f, 2.0f)
                .rotateY((float) Math.toRadians(37.0))
                .rotateX((float) Math.toRadians(-14.0))
                .scale(1.3f);

        BonePalette palette = new BonePalette();
        palette.set(palette.reserve(1), bone);

        Vector3f point = new Vector3f(0.3f, 1.7f, -0.9f);
        Vector3f expected = bone.transformPosition(new Vector3f(point));
        Vector3f actual = skin(palette.floats(), 0, point);

        assertEquals(expected.x, actual.x, TOLERANCE);
        assertEquals(expected.y, actual.y, TOLERANCE);
        assertEquals(expected.z, actual.z, TOLERANCE);

        Vector3f transposed = new Matrix4f(bone).transpose()
                .transformPosition(new Vector3f(point));
        assertNotEquals(transposed.x, actual.x, TOLERANCE,
                "a rotated bone tells rows from columns apart");
    }

    /**
     * {@code vec4(position, 1.0) * palette[bone]} as the vertex shader writes it:
     * each of the three {@code vec4} columns dots against the vertex.
     */
    private static Vector3f skin(float[] palette, int slot, Vector3f point) {
        int at = slot * BonePalette.FLOATS_PER_BONE;
        return new Vector3f(
                dot(palette, at, point),
                dot(palette, at + 4, point),
                dot(palette, at + 8, point));
    }

    private static float dot(float[] palette, int at, Vector3f point) {
        return palette[at] * point.x + palette[at + 1] * point.y
                + palette[at + 2] * point.z + palette[at + 3];
    }

    @Test
    void aFreshPaletteIsEmpty() {
        assertTrue(new BonePalette().size() == 0);
    }
}
