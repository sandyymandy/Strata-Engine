package engine.helios.rendering.rendering.mesh;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// SkinnedVertexLayoutTest
// ===============================================================

/**
 * The two packed words a skinned vertex carries.
 *
 * <p>Both are read by the GPU and neither can be inspected there, so the round
 * trip is the only place the byte order is ever checked. Getting it backwards
 * does not fail: it blends a vertex against the wrong bones at the wrong
 * strengths, which looks like a rigging problem rather than a packing one.
 */
final class SkinnedVertexLayoutTest {

    /** One unorm8 step, which is the most a weight can move through the pack. */
    private static final float STEP = 1.0f / 255.0f;

    @Test
    void strideMatchesTheDeclaredAttributes() {
        assertEquals(44, SkinnedVertexLayout.STRIDE_BYTES);
        assertEquals(36, SkinnedVertexLayout.OFFSET_BONE_INDICES);
        assertEquals(40, SkinnedVertexLayout.OFFSET_BONE_WEIGHTS);
    }

    @Test
    void indicesSurviveTheRoundTrip() {
        int[] indices = {7, 0, 255, 19};
        int packed = SkinnedVertexLayout.packIndices(indices, 0);

        for (int i = 0; i < indices.length; i++) {
            assertEquals(indices[i], SkinnedVertexLayout.unpackIndex(packed, i),
                    "influence " + i);
        }
    }

    @Test
    void influenceZeroIsTheLowByte() {
        int packed = SkinnedVertexLayout.packIndices(new int[]{1, 2, 3, 4}, 0);
        assertEquals(1, packed & 0xFF);
    }

    @Test
    void packsFromAnOffsetIntoASharedArray() {
        int[] indices = {9, 9, 9, 9, 3, 4, 5, 6};
        int packed = SkinnedVertexLayout.packIndices(indices, 4);

        assertEquals(3, SkinnedVertexLayout.unpackIndex(packed, 0));
        assertEquals(6, SkinnedVertexLayout.unpackIndex(packed, 3));
    }

    @Test
    void aBoneIndexPastAByteIsRefused() {
        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class,
                () -> SkinnedVertexLayout.packIndices(new int[]{256, 0, 0, 0}, 0));
        assertTrue(thrown.getMessage().contains("256"),
                "the message names the offending index");
    }

    @Test
    void weightsSurviveTheRoundTripWithinAQuantisationStep() {
        float[] weights = {0.5f, 0.25f, 0.125f, 0.125f};
        int packed = SkinnedVertexLayout.packWeights(weights, 0);

        float sum = 0.0f;
        for (int i = 0; i < weights.length; i++) {
            float unpacked = SkinnedVertexLayout.unpackWeight(packed, i);
            assertEquals(weights[i], unpacked, STEP, "influence " + i);
            sum += unpacked;
        }
        assertEquals(1.0f, sum, 2 * STEP, "a set that summed to one still nearly does");
    }

    @Test
    void aRigidVertexPacksAsFullWeightOnOneBone() {
        int packed = SkinnedVertexLayout.packWeights(new float[]{1.0f, 0.0f, 0.0f, 0.0f}, 0);

        assertEquals(1.0f, SkinnedVertexLayout.unpackWeight(packed, 0));
        assertEquals(0.0f, SkinnedVertexLayout.unpackWeight(packed, 1));
        assertEquals(0.0f, SkinnedVertexLayout.unpackWeight(packed, 2));
        assertEquals(0.0f, SkinnedVertexLayout.unpackWeight(packed, 3));
    }

    @Test
    void weightsOutsideTheUnitRangeAreClamped() {
        int packed = SkinnedVertexLayout.packWeights(new float[]{1.4f, -0.2f, 0.0f, 0.0f}, 0);

        assertEquals(1.0f, SkinnedVertexLayout.unpackWeight(packed, 0));
        assertEquals(0.0f, SkinnedVertexLayout.unpackWeight(packed, 1));
    }
}
