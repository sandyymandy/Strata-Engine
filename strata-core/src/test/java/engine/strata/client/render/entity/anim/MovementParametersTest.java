package engine.strata.client.render.entity.anim;

import engine.strata.common.entity.anim.Parameters;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// MovementParametersTest
// ===============================================================

/**
 * Deriving locomotion from positions the client already has.
 *
 * <p>§9's rule under test: <b>the wire carries what the client could not have
 * worked out.</b> Nothing here receives anything; it measures, from the same
 * interpolated positions the renderer was going to draw at anyway.
 */
final class MovementParametersTest {

    private static final float TOLERANCE = 0.05f;

    /** A sixtieth of a second, which is roughly a frame. */
    private static final float FRAME = 1.0f / 60.0f;

    @Test
    void oneSightingOfAnEntityIsNotAMovement() {
        /*
         * The first frame produces no speed, because one position is not a velocity.
         * The alternative is treating the distance from the origin as one, which would
         * have every entity sprinting on the frame it appeared.
         */
        MovementParameters movement = new MovementParameters();
        Parameters parameters = parameters();

        movement.measure(1, 900.0, 64.0, -300.0, FRAME, parameters);

        assertEquals(0.0f, parameters.floatValue("speed"), 0.0001f);
    }

    @Test
    void aWalkingEntityReachesItsRealSpeed() {
        MovementParameters movement = new MovementParameters();
        Parameters parameters = parameters();

        /* Four blocks a second along X, for a second. */
        double x = 0.0;
        for (int frame = 0; frame < 60; frame++) {
            movement.measure(1, x, 64.0, 0.0, FRAME, parameters);
            x += 4.0 * FRAME;
        }

        assertEquals(4.0f, parameters.floatValue("speed"), TOLERANCE);
    }

    @Test
    void speedIsHorizontalSoFallingIsNotRunning() {
        /*
         * A character in freefall is not walking, and a locomotion graph reading their
         * descent as ground speed would play a sprint in mid-air.
         */
        MovementParameters movement = new MovementParameters();
        Parameters parameters = parameters();

        double y = 64.0;
        for (int frame = 0; frame < 60; frame++) {
            movement.measure(1, 0.0, y, 0.0, FRAME, parameters);
            y -= 20.0 * FRAME;
        }

        assertEquals(0.0f, parameters.floatValue("speed"), 0.0001f);
        assertFalse(parameters.booleanValue("grounded"), "and it noticed the fall");
    }

    @Test
    void standingStillReadsAsExactlyStill() {
        /*
         * Snapped to zero below a threshold rather than left as a tiny residue, so that
         * a graph testing "speed < 0.4" is not decided by floating-point noise from an
         * interpolated position.
         */
        MovementParameters movement = new MovementParameters();
        Parameters parameters = parameters();

        for (int frame = 0; frame < 120; frame++) {
            movement.measure(1, 10.0, 64.0, 10.0, FRAME, parameters);
        }

        assertEquals(0.0f, parameters.floatValue("speed"), 0.0001f);
        assertTrue(parameters.booleanValue("grounded"));
    }

    @Test
    void theSameMotionGivesTheSameSpeedAtAnyFrameRate() {
        /*
         * The smoothing is raised to the elapsed time rather than applied per frame,
         * so a machine at thirty frames a second reaches a run at the same moment as
         * one at two hundred. Applied per frame instead, the fast machine would smooth
         * seven times harder and lag visibly behind the slow one.
         */
        assertEquals(speedAfter(1.0f / 30.0f), speedAfter(1.0f / 240.0f), 0.1f,
                "frame rate must not change how fast an entity appears to move");
    }

    @Test
    void anEntityThatLeavesIsForgotten() {
        MovementParameters movement = new MovementParameters();
        Parameters parameters = parameters();

        movement.measure(1, 0.0, 64.0, 0.0, FRAME, parameters);
        movement.measure(2, 0.0, 64.0, 0.0, FRAME, parameters);
        movement.measure(1, 1.0, 64.0, 0.0, FRAME, parameters);

        assertTrue(movement.speedOf(1) > 0.0f);
        movement.retain(Set.of(2));
        assertEquals(0.0f, movement.speedOf(1), 0.0001f, "entity one should have been dropped");
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    /** Walks an entity at four blocks a second for one second at a given frame time. */
    private static float speedAfter(float frameSeconds) {
        MovementParameters movement = new MovementParameters();
        Parameters parameters = parameters();

        double x = 0.0;
        for (float elapsed = 0.0f; elapsed < 1.0f; elapsed += frameSeconds) {
            movement.measure(1, x, 64.0, 0.0, frameSeconds, parameters);
            x += 4.0 * frameSeconds;
        }
        return parameters.floatValue("speed");
    }

    private static Parameters parameters() {
        return new Parameters(Map.of(
                MovementParameters.SPEED, new Parameters.Declaration(
                        MovementParameters.SPEED, Parameters.Kind.FLOAT, 0.0f),
                MovementParameters.GROUNDED, new Parameters.Declaration(
                        MovementParameters.GROUNDED, Parameters.Kind.BOOLEAN, 1.0f)));
    }
}
