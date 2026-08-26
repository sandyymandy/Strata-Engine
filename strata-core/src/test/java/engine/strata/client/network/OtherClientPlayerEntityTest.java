package engine.strata.client.network;

import engine.helios.physics.entity.EntityBody;
import engine.strata.common.registries.EntityRegistry;
import engine.strata.common.testsupport.TestRegistries;
import engine.strata.common.world.ClientWorld;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

// ===============================================================
// OtherClientPlayerEntityTest
// ===============================================================

/**
 * Covers the two things a client does with somebody else's player: hold exactly what the
 * server said, and draw it somewhere between the last two answers.
 *
 * <p>Those pull in opposite directions, which is why both are pinned here. Interpolation
 * that leaked into the authoritative position would be the client deciding where another
 * player is; an authoritative position that stepped straight to each update would be a
 * remote player teleporting between ticks.
 */
final class OtherClientPlayerEntityTest {

    private static final double TOLERANCE = 1.0e-9;

    private ClientWorld world;
    private OtherClientPlayerEntity other;

    @BeforeEach
    void mirrorAWorld() {
        TestRegistries.install();
        world = new ClientWorld("Mirror", 1L);
        other = new OtherClientPlayerEntity(EntityRegistry.PLAYER, world);
        world.addEntity(other);
    }

    // ===============================================================
    // Authority
    // ===============================================================

    @Test
    void thePositionIsExactlyWhatTheServerSaid() {
        other.applyServerUpdate(10.0, 64.5, -3.25, 90.0f, 15.0f, true);

        assertEquals(10.0, other.getPosition().getX(), TOLERANCE);
        assertEquals(64.5, other.getPosition().getY(), TOLERANCE);
        assertEquals(-3.25, other.getPosition().getZ(), TOLERANCE);
        assertEquals(90.0f, other.getHeadYaw(), TOLERANCE);
        assertEquals(15.0f, other.getHeadPitch(), TOLERANCE);
    }

    /**
     * A remote player is never stepped, so nothing else would ever move its body. Left
     * unsynced, the collision box stays where the player spawned for the rest of the
     * session while the entity walks away from it.
     */
    @Test
    void theCollisionBodyFollowsTheAuthoritativePosition() {
        other.applyServerUpdate(24.0, 70.0, 8.0, 0.0f, 0.0f, true);

        EntityBody body = world.getPhysicsManager().bodyOf(other);
        assertNotNull(body, "adding a player to a world should register a body for it");
        assertEquals(24.0, body.getPosX(), TOLERANCE);
        assertEquals(70.0, body.getPosY(), TOLERANCE);
        assertEquals(8.0, body.getPosZ(), TOLERANCE);
    }

    // ===============================================================
    // The view
    // ===============================================================

    /**
     * With nothing to come from, the first update is both ends of the segment. Otherwise
     * a player who joined at the far side of the world would be drawn sliding in from the
     * origin.
     */
    @Test
    void theFirstUpdateIsDrawnWhereItIs() {
        other.applyServerUpdate(100.0, 64.0, 100.0, 0.0f, 0.0f, true);

        assertEquals(100.0, other.renderX(0.0f), TOLERANCE);
        assertEquals(100.0, other.renderX(0.5f), TOLERANCE);
        assertEquals(100.0, other.renderZ(1.0f), TOLERANCE);
    }

    @Test
    void theViewSitsBetweenTheLastTwoAnswers() {
        other.applyServerUpdate(0.0, 64.0, 0.0, 0.0f, 0.0f, true);
        other.applyServerUpdate(10.0, 68.0, -20.0, 0.0f, 0.0f, true);

        assertEquals(0.0, other.renderX(0.0f), TOLERANCE, "no progress is the older answer");
        assertEquals(5.0, other.renderX(0.5f), TOLERANCE);
        assertEquals(10.0, other.renderX(1.0f), TOLERANCE, "a whole tick is the newer answer");
        assertEquals(66.0, other.renderY(0.5f), TOLERANCE);
        assertEquals(-10.0, other.renderZ(0.5f), TOLERANCE);
    }

    /** Only the last two matter: an older answer has been superseded twice over. */
    @Test
    void athirdAnswerRetiresTheFirst() {
        other.applyServerUpdate(0.0, 64.0, 0.0, 0.0f, 0.0f, true);
        other.applyServerUpdate(10.0, 64.0, 0.0, 0.0f, 0.0f, true);
        other.applyServerUpdate(20.0, 64.0, 0.0, 0.0f, 0.0f, true);

        assertEquals(10.0, other.renderX(0.0f), TOLERANCE);
        assertEquals(20.0, other.renderX(1.0f), TOLERANCE);
    }

    /**
     * A frame drawn late reports more than a whole tick of progress, and extrapolating on
     * it would put a remote player somewhere the server has not said they are.
     */
    @Test
    void theViewNeverRunsPastTheNewestAnswer() {
        other.applyServerUpdate(0.0, 64.0, 0.0, 0.0f, 0.0f, true);
        other.applyServerUpdate(10.0, 64.0, 0.0, 0.0f, 0.0f, true);

        assertEquals(10.0, other.renderX(1.8f), TOLERANCE);
        assertEquals(0.0, other.renderX(-0.5f), TOLERANCE);
    }

    /**
     * Turning past due south crosses from 179 degrees to -179, which is two degrees of
     * turn. Interpolated the long way, a remote player spins on the spot every time they
     * look behind them.
     */
    @Test
    void lookAnglesTakeTheShortWayRound() {
        other.applyServerUpdate(0.0, 64.0, 0.0, 179.0f, 0.0f, true);
        other.applyServerUpdate(0.0, 64.0, 0.0, -179.0f, 0.0f, true);

        /* Halfway through two degrees of turn starting at 179, which is 180 — the same
         * bearing as -179's own side of the wrap, and nothing like the 0 that
         * interpolating the long way round would give. */
        assertEquals(180.0f, other.renderYaw(0.5f), 1.0e-4f);
    }

    /** Pitch does not wrap in practice, but it is interpolated by the same rule. */
    @Test
    void pitchIsInterpolatedToo() {
        other.applyServerUpdate(0.0, 64.0, 0.0, 0.0f, -30.0f, true);
        other.applyServerUpdate(0.0, 64.0, 0.0, 0.0f, 30.0f, true);

        assertEquals(-30.0f, other.renderPitch(0.0f), 1.0e-4f);
        assertEquals(0.0f, other.renderPitch(0.5f), 1.0e-4f);
        assertEquals(30.0f, other.renderPitch(1.0f), 1.0e-4f);
    }
}
