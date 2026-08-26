package engine.strata.common.entity;

import engine.strata.common.entity.util.EntityKey;
import engine.strata.api.registry.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// HeadTrackingTest
// ===============================================================

/**
 * How the body follows the head, which is angle arithmetic on the tick.
 *
 * <p>The rule is that looking around turns the head alone until the head would
 * be facing further round than a neck allows, and only then does the body come
 * with it. Getting it wrong is not subtle to look at &mdash; a body that turns
 * with every mouse movement reads as an entity on a turntable, and one that
 * never turns lets a character look straight through its own spine &mdash; but
 * it is nearly impossible to judge which of the two is happening from a
 * screenshot, which is what makes it worth pinning here.
 *
 * <p>No renderer is involved. This is the simulation deciding where a body is
 * pointing, and the view merely draws it.
 */
final class HeadTrackingTest {

    private static final float TOLERANCE = 0.001f;

    /** The limit the entity declares: how far the head may lead the body. */
    private static final float LIMIT = 60.0f;

    // ===============================================================
    // The body follows, but only when it has to
    // ===============================================================

    @Test
    void aTurnInsideTheLimitMovesTheHeadAndNotTheBodyAtAll() {
        /*
         * The whole point of the limit. A body that crept towards the head - even at
         * forty percent of the gap a tick - leaves the head leading by almost nothing
         * within a few ticks, so the head bone barely turns and a character appears to
         * pivot from the waist for the smallest glance.
         */
        Entity entity = player();
        entity.setHeadYaw(20.0f);
        entity.tick();

        assertEquals(20.0f, entity.getHeadYaw(), TOLERANCE, "the head goes where it was told");
        assertEquals(0.0f, entity.getBodyYaw(), TOLERANCE, "and the body stays where it was");
    }

    @Test
    void theBodyNeverLetsTheHeadLeadItByMoreThanTheLimit() {
        Entity entity = player();

        /* Turn a long way, then let the body settle over many ticks. */
        entity.setHeadYaw(170.0f);
        for (int tick = 0; tick < 200; tick++) {
            entity.tick();
        }

        float lead = Math.abs(difference(entity.getHeadYaw(), entity.getBodyYaw()));
        assertTrue(lead <= LIMIT + TOLERANCE,
                "the head led the body by " + lead + " degrees, past the " + LIMIT + " limit");
    }

    @Test
    void theBodyNeverCreepsTowardsAHeadHeldInsideTheLimit() {
        /*
         * Held at the limit exactly, and held there. A body that eased round would
         * eventually face the same way and leave the head straight, quietly undoing the
         * turn the player asked for.
         */
        Entity entity = player();
        entity.setHeadYaw(LIMIT);
        for (int tick = 0; tick < 200; tick++) {
            entity.tick();
        }

        assertEquals(0.0f, entity.getBodyYaw(), TOLERANCE,
                "the head is still within its neck, so nothing drags the body");
    }

    @Test
    void pastTheLimitTheBodyIsDraggedJustFarEnough() {
        Entity entity = player();
        entity.setHeadYaw(100.0f);
        entity.tick();

        assertEquals(100.0f - LIMIT, entity.getBodyYaw(), TOLERANCE,
                "the body moves exactly as far as the head went past its limit");
        assertEquals(LIMIT, Math.abs(difference(entity.getHeadYaw(), entity.getBodyYaw())),
                TOLERANCE, "leaving the head leading by exactly the limit");
    }

    @Test
    void keepingTheHeadTurningKeepsDraggingTheBody() {
        /* Turning past the limit and carrying on is what spinning on the spot is. */
        Entity entity = player();
        for (float yaw = 0.0f; yaw <= 160.0f; yaw += 20.0f) {
            entity.setHeadYaw(yaw);
            entity.tick();
        }

        assertEquals(160.0f - LIMIT, entity.getBodyYaw(), TOLERANCE);
    }

    @Test
    void aFastTurnPastTheLimitBringsTheBodyImmediately() {
        Entity entity = player();

        /*
         * One tick, a long way. Easing the body round at ten degrees a tick would leave
         * a character looking through their own back for two seconds, so a fast turn is
         * the case that snaps.
         */
        entity.setHeadYaw(180.0f);
        entity.tick();

        float lead = Math.abs(difference(entity.getHeadYaw(), entity.getBodyYaw()));
        assertTrue(lead <= LIMIT + TOLERANCE,
                "a fast turn left the head leading by " + lead + " degrees");
    }

    @Test
    void theBodyDoesNotDriftWhileTheHeadIsStill() {
        Entity entity = player();
        entity.setHeadYaw(0.0f);
        entity.setBodyYaw(0.0f);
        for (int tick = 0; tick < 50; tick++) {
            entity.tick();
        }

        assertEquals(0.0f, entity.getBodyYaw(), TOLERANCE,
                "nothing is turning, so nothing should move");
    }

    // ===============================================================
    // Crossing the back of the compass
    // ===============================================================

    @Test
    void turningPastDueSouthTakesTheShortWayRound() {
        /*
         * 170 to -170 is twenty degrees of turn and 340 degrees of arithmetic. An
         * entity that took the long way would spin its body most of a full circle
         * every time a player looked behind them.
         */
        Entity entity = player();
        entity.setHeadYaw(170.0f);
        entity.setBodyYaw(170.0f);

        entity.setHeadYaw(-170.0f);
        entity.tick();

        float moved = Math.abs(difference(entity.getBodyYaw(), 170.0f));
        assertTrue(moved <= 20.0f + TOLERANCE,
                "the body moved " + moved + " degrees for a twenty degree turn");
    }

    @Test
    void everyAngleItReportsIsNormalised() {
        Entity entity = player();

        /* Spin a long way in small steps; a body yaw that accumulated would run away. */
        for (int step = 0; step < 40; step++) {
            entity.setHeadYaw(step * 30.0f);
            entity.tick();
            assertTrue(entity.getBodyYaw() >= -180.0f && entity.getBodyYaw() <= 180.0f,
                    "body yaw left [-180, 180]: " + entity.getBodyYaw());
        }
    }

    // ===============================================================
    // Pitch
    // ===============================================================

    @Test
    void pitchIsTheHeadsAloneAndNeverReachesTheBody() {
        /*
         * A body that pitched with the head would tip a standing character over
         * backwards every time they looked up.
         */
        Entity entity = player();
        entity.setHeadPitch(-80.0f);
        entity.tick();

        assertEquals(-80.0f, entity.getHeadPitch(), TOLERANCE);
        assertEquals(0.0f, entity.getBodyYaw(), TOLERANCE, "pitch does not turn a body");
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    // ===============================================================
    // Walking turns the body; standing still does not
    // ===============================================================

    @Test
    void walkingTurnsTheBodyTheWayItIsTravelling() {
        /*
         * Standing still, the body waits for the neck. Walking, it must not: a character
         * who crosses a room while their torso stays pointed where they were looking a
         * moment ago reads as broken long before anybody works out why.
         *
         * Walking forward is the ordinary case - the head is looking where the feet are
         * going - and there the body arrives at the travel heading exactly.
         */
        Entity entity = player();
        entity.setHeadYaw(90.0f);
        walk(entity, 1.0, 0.0, 40);

        assertEquals(90.0f, entity.getBodyYaw(), 1.0f,
                "walking east should leave the body facing east");
    }

    @Test
    void strafingTurnsTheBodyAsFarAsTheNeckAllowsAndNoFurther() {
        /*
         * The two rules meeting. Travel says face east; the neck says the head may not
         * lead the body by more than the limit, and the head is looking north. The neck
         * wins the argument, which is what a person walking sideways actually does: the
         * shoulders come round part of the way and the legs do the rest.
         */
        Entity entity = player();
        entity.setHeadYaw(0.0f);
        walk(entity, 1.0, 0.0, 40);

        assertEquals(LIMIT, entity.getBodyYaw(), 1.0f,
                "the body should stop where the neck stops it");
        assertEquals(0.0f, entity.getHeadYaw(), TOLERANCE,
                "and the head is where the camera left it");
    }

    @Test
    void aBodyTurnTakesMoreThanOneTick() {
        /*
         * At eighty ticks a second, a body that reached its heading in one tick would
         * flick between headings on any path that curves, which reads as a jitter rather
         * than as a turn.
         */
        Entity entity = player();
        entity.setHeadYaw(90.0f);
        walk(entity, 1.0, 0.0, 1);

        float afterOneTick = entity.getBodyYaw();
        assertTrue(afterOneTick > 0.0f, "the body did not begin to turn at all");
        assertTrue(afterOneTick < 90.0f,
                "the body snapped to its heading in a single tick: " + afterOneTick);
    }

    @Test
    void standingStillLeavesTheBodyWhereItWas() {
        /*
         * The floor under "moving". Without it an entity resting on a slope would take
         * its heading from whichever way the solver nudged it last.
         */
        Entity entity = player();
        entity.setBodyYaw(30.0f);
        entity.setHeadYaw(30.0f);

        for (int tick = 0; tick < 20; tick++) {
            entity.tick();
        }

        assertEquals(30.0f, entity.getBodyYaw(), TOLERANCE);
    }

    /**
     * Moves the entity and then steps it, which is the order the world does it in: a tick
     * measures the step that has just been taken.
     */
    private static void walk(Entity entity, double perTickX, double perTickZ, int ticks) {
        for (int tick = 0; tick < ticks; tick++) {
            entity.setPosition(entity.getPosition().add(perTickX, 0.0, perTickZ));
            entity.tick();
        }
    }

    private static Entity player() {
        /*
         * Built directly rather than taken from the registry, which needs the whole
         * registry system stood up first. Head tracking reads two angles and a
         * constant; none of that is registry business.
         */
        EntityKey<StubEntity> key = EntityKey.Builder
                .<StubEntity>create((type, world) -> new StubEntity(type))
                .dimensions(1, 2)
                .build(Identifier.ofEngine("head_tracking_test"));
        return new StubEntity(key);
    }

    /** The shorter of the two ways round between two angles. */
    private static float difference(float from, float to) {
        float delta = (from - to) % 360.0f;
        if (delta > 180.0f) {
            delta -= 360.0f;
        } else if (delta < -180.0f) {
            delta += 360.0f;
        }
        return delta;
    }

    /**
     * An entity with no world behind it.
     *
     * <p>Head tracking reads and writes two angles and touches nothing else, so a
     * world, a physics body and a chunk source would all be setup that the
     * behaviour under test never looks at.
     */
    private static final class StubEntity extends Entity {

        StubEntity(EntityKey<?> key) {
            super(key, null);
        }
    }
}
