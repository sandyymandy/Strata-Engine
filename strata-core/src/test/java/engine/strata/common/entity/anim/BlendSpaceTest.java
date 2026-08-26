package engine.strata.common.entity.anim;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// BlendSpaceTest
// ===============================================================

/**
 * Weighting clips by a parameter, which is arithmetic over a handful of numbers.
 *
 * <p>The property every case here checks first is that the weights sum to one. A
 * blend that summed to more would over-pose a skeleton and one that summed to less
 * would drag it toward its bind pose, and both look like a bad clip rather than a
 * bad mix.
 */
final class BlendSpaceTest {

    private static final float TOLERANCE = 0.0001f;

    // ===============================================================
    // One dimension
    // ===============================================================

    @Test
    void landingOnAPointPlaysThatClipAlone() {
        BlendSpace blend = locomotion();
        float[] weights = new float[3];

        blend.weigh(at(2.0f), weights);

        assertEquals(0.0f, weights[0], TOLERANCE);
        assertEquals(1.0f, weights[1], TOLERANCE, "exactly at walk is walk");
        assertEquals(0.0f, weights[2], TOLERANCE);
    }

    @Test
    void betweenTwoPointsMixesJustThoseTwo() {
        BlendSpace blend = locomotion();
        float[] weights = new float[3];

        /* Halfway between walk at 2 and run at 6. */
        blend.weigh(at(4.0f), weights);

        assertEquals(0.0f, weights[0], TOLERANCE, "idle is not involved at four blocks a second");
        assertEquals(0.5f, weights[1], TOLERANCE);
        assertEquals(0.5f, weights[2], TOLERANCE);
    }

    @Test
    void pastEitherEndTheNearestPointTakesEverything() {
        /*
         * Rather than extrapolating. A character sprinting faster than the fastest clip
         * was authored for should play that clip, not a hundred and forty percent of it.
         */
        BlendSpace blend = locomotion();
        float[] weights = new float[3];

        blend.weigh(at(-5.0f), weights);
        assertEquals(1.0f, weights[0], TOLERANCE);

        blend.weigh(at(99.0f), weights);
        assertEquals(1.0f, weights[2], TOLERANCE);
    }

    @Test
    void theWeightsAlwaysSumToOne() {
        BlendSpace blend = locomotion();
        float[] weights = new float[3];

        for (float speed = -1.0f; speed <= 8.0f; speed += 0.13f) {
            blend.weigh(at(speed), weights);
            float total = weights[0] + weights[1] + weights[2];
            assertEquals(1.0f, total, 0.0001f, "did not sum to one at speed " + speed);
        }
    }

    @Test
    void aSpaceWithOnePointIsThatPoint() {
        BlendSpace blend = new BlendSpace("speed", null,
                List.of(new BlendSpace.Point("only", 0.0f, 0.0f)));
        float[] weights = new float[1];

        blend.weigh(at(50.0f), weights);
        assertEquals(1.0f, weights[0], TOLERANCE);
    }

    // ===============================================================
    // Two dimensions
    // ===============================================================

    @Test
    void landingOnAPointInTwoDimensionsPlaysThatClipAlone() {
        /*
         * The guard against dividing by a zero distance, and the right answer besides:
         * standing exactly on a sample should be that sample, not a mix that happens to
         * be dominated by it.
         */
        BlendSpace blend = strafe();
        float[] weights = new float[4];

        blend.weigh(at(0.0f, 1.0f), weights);

        assertEquals(1.0f, weights[1], TOLERANCE);
        assertEquals(0.0f, weights[0] + weights[2] + weights[3], TOLERANCE);
    }

    @Test
    void theCentreOfFourSymmetricPointsMixesThemEqually() {
        BlendSpace blend = strafe();
        float[] weights = new float[4];

        blend.weigh(at(0.0f, 0.0f), weights);

        for (int i = 0; i < 4; i++) {
            assertEquals(0.25f, weights[i], TOLERANCE,
                    "point " + i + " should have an equal share at the centre");
        }
    }

    @Test
    void theNearestPointDominates() {
        BlendSpace blend = strafe();
        float[] weights = new float[4];

        blend.weigh(at(0.0f, 0.8f), weights);

        for (int i = 0; i < 4; i++) {
            if (i != 1) {
                assertTrue(weights[1] > weights[i],
                        "the point at (0, 1) should outweigh point " + i);
            }
        }
    }

    @Test
    void twoDimensionalWeightsAlsoSumToOne() {
        BlendSpace blend = strafe();
        float[] weights = new float[4];

        for (float x = -2.0f; x <= 2.0f; x += 0.31f) {
            for (float y = -2.0f; y <= 2.0f; y += 0.29f) {
                blend.weigh(at(x, y), weights);
                float total = weights[0] + weights[1] + weights[2] + weights[3];
                assertEquals(1.0f, total, 0.0001f,
                        "did not sum to one at (" + x + ", " + y + ")");
            }
        }
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    /** Idle, walk and run along one axis. */
    private static BlendSpace locomotion() {
        return new BlendSpace("speed", null, List.of(
                new BlendSpace.Point("idle", 0.0f, 0.0f),
                new BlendSpace.Point("walk", 2.0f, 0.0f),
                new BlendSpace.Point("run", 6.0f, 0.0f)));
    }

    /** Four directions around an origin. */
    private static BlendSpace strafe() {
        return new BlendSpace("x", "y", List.of(
                new BlendSpace.Point("left", -1.0f, 0.0f),
                new BlendSpace.Point("forward", 0.0f, 1.0f),
                new BlendSpace.Point("right", 1.0f, 0.0f),
                new BlendSpace.Point("back", 0.0f, -1.0f)));
    }

    private static Parameters at(float speed) {
        Parameters parameters = new Parameters(Map.of(
                "speed", new Parameters.Declaration("speed", Parameters.Kind.FLOAT, 0.0f)));
        parameters.setFloat("speed", speed);
        return parameters;
    }

    private static Parameters at(float x, float y) {
        Parameters parameters = new Parameters(Map.of(
                "x", new Parameters.Declaration("x", Parameters.Kind.FLOAT, 0.0f),
                "y", new Parameters.Declaration("y", Parameters.Kind.FLOAT, 0.0f)));
        parameters.setFloat("x", x);
        parameters.setFloat("y", y);
        return parameters;
    }
}
