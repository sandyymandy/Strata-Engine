package engine.helios.physics.entity;

import engine.helios.physics.RigidBody;
import engine.helios.physics.material.PhysicsMaterialType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// EntityBodySnapTest
// ===============================================================

/**
 * Covers {@link EntityBody#snapTo}, which is what a client does with a correction it
 * has decided to accept.
 *
 * <p>The interesting assertions are the two that are easy to get wrong and invisible
 * when you do: that the velocity is overwritten rather than kept, and that the entity
 * bridge is written as well as the body.
 */
final class EntityBodySnapTest {

    @Test
    void aSnapOverwritesPositionAndVelocityTogether() {
        EntityBody body = bodyAt(0, 64, 0);
        body.applyImpulse(3.0, -9.0, 2.0);

        body.snapTo(10, 70, -5, 0, 0, 0, false);

        assertEquals(10, body.getPosX());
        assertEquals(70, body.getPosY());
        assertEquals(-5, body.getPosZ());
        assertEquals(0, body.getVelX(),
                "a body moved to the server's feet while keeping its own momentum is "
                        + "corrected in position and wrong in its derivative");
        assertEquals(0, body.getVelY());
        assertEquals(0, body.getVelZ());
    }

    @Test
    void aSnapWritesThroughToTheEntity() {
        RigidBody entity = new TestEntity();
        entity.setPosition(0, 64, 0);
        EntityBody body = new EntityBody(entity);

        body.snapTo(1, 2, 3, 0, 0, 0, true);

        assertEquals(1, entity.getPosition().getX(),
                "the body and the bridge hold positions separately; a snap that set "
                        + "one and not the other would be undone on the next read");
        assertEquals(2, entity.getPosition().getY());
        assertEquals(3, entity.getPosition().getZ());
        assertTrue(entity.isOnGround());
    }

    @Test
    void aSnapCarriesTheGroundFlagBothWays() {
        EntityBody body = bodyAt(0, 64, 0);

        body.snapTo(0, 64, 0, 0, 0, 0, true);
        assertTrue(body.isOnGround());

        body.snapTo(0, 70, 0, 0, -5, 0, false);
        assertFalse(body.isOnGround(), "a correction mid-fall must not land the body");
    }

    @Test
    void aSnapKeepsTheLastKnownGroundMaterial() {
        EntityBody body = bodyAt(0, 64, 0);
        body.groundContact = new GroundContact(true, PhysicsMaterialType.ICE, 64.0);

        body.snapTo(1, 64, 1, 0, 0, 0, true);

        assertSame(PhysicsMaterialType.ICE, body.getGroundMaterial(),
                "the authority does not send a material and the solver re-probes it; "
                        + "the last known surface beats a default for the one step "
                        + "that reads it first");
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    private static EntityBody bodyAt(double x, double y, double z) {
        RigidBody entity = new TestEntity();
        entity.setPosition(x, y, z);
        return new EntityBody(entity);
    }

    /** A rigid body with no behaviour of its own: the bridge is all this test needs. */
    private static final class TestEntity extends RigidBody {
    }
}
