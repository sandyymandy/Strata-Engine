package engine.helios.physics.dynamic;

import engine.helios.physics.core.PhysicsConfig;
import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

// ===============================================================
// PlayerManipulator
// ===============================================================

/**
 * Physics-based object holding — the "Bethesda grab" system.
 *
 * <p><b>Hold mechanics.</b> A held {@link DynamicBody} remains a fully active
 * physics body: it collides with the world and other entities throughout the
 * hold. A spring-damper force pulls it toward a target point
 * {@link PhysicsConfig#HOLD_DISTANCE} blocks in front of the player's camera.
 * The spring acceleration is divided by the body's mass, so heavy props lag
 * behind movement and light ones snap quickly — giving each object a distinct
 * physical weight.
 *
 * <p><b>Distance disconnect.</b> If the body's position drifts further than
 * {@link #MAX_HOLD_DISTANCE} from its target (because world geometry is
 * blocking it), the hold breaks automatically to prevent the player dragging
 * objects through walls.
 *
 * <p><b>Look direction.</b> The hold target is computed from the camera's full
 * 3D look direction (pitch + yaw) supplied by the caller each tick via
 * {@link #tick}. The target correctly follows vertical camera movement.
 */
public final class PlayerManipulator {

    private static final Logger LOG = CoreLogger.get(PlayerManipulator.class);

    // ═══════════════════════════════════════════════════════════════════════
    // Tuning
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Maximum allowed distance between the held body and the hold-point target.
     * Exceeding this drops the object — prevents dragging it through walls.
     */
    public static final double MAX_HOLD_DISTANCE = 4.0;

    /** Throw speed in blocks/s applied to the body on {@link #throwHeld}. */
    private static final double DEFAULT_THROW_SPEED = 18.0;

    // ═══════════════════════════════════════════════════════════════════════
    // State
    // ═══════════════════════════════════════════════════════════════════════

    private DynamicBody heldBody = null;

    // ═══════════════════════════════════════════════════════════════════════
    // Grab / release
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Picks up a body. The body stays physics-active; the manipulator drives
     * it toward the hold point each tick.
     *
     * @return {@code true} if the grab succeeded (was not already holding).
     */
    public boolean grab(DynamicBody body) {
        if (heldBody != null || body == null) return false;
        heldBody = body;
        heldBody.held = true;
        heldBody.sleepTracker.wake();
        LOG.debug("[PlayerManipulator] - Grab - Body {}", body.getId());
        return true;
    }

    /**
     * Releases the held body, preserving whatever velocity the hold
     * spring-damper has built up.
     *
     * <p>The spring in {@link #tick} continuously chases the camera's hold
     * point, so a fast camera flick just before release leaves the body with
     * real momentum. Zeroing velocity here would erase that momentum on every
     * drop, making it impossible to fling an object — the body would simply
     * fall straight down under gravity from wherever it was released.
     */
    public void release() {
        if (heldBody != null) {
            heldBody.held = false;
            LOG.debug("[PlayerManipulator] - Release - Body {}", heldBody.getId());
        }
        heldBody = null;
    }

    /**
     * Throws the held body along the given world-space direction vector.
     *
     * @param lookDirX look direction unit X.
     * @param lookDirY look direction unit Y.
     * @param lookDirZ look direction unit Z.
     * @param speed    launch speed in blocks/s.
     */
    public void throwHeld(double lookDirX, double lookDirY, double lookDirZ, double speed) {
        if (heldBody == null) return;
        heldBody.held = false;
        heldBody.applyImpulse(lookDirX * speed, lookDirY * speed, lookDirZ * speed);
        LOG.debug("[PlayerManipulator] - Throw - speed={} body={}", speed, heldBody.getId());
        heldBody = null;
    }

    /** Overload using {@link #DEFAULT_THROW_SPEED}. */
    public void throwHeld(double lookDirX, double lookDirY, double lookDirZ) {
        throwHeld(lookDirX, lookDirY, lookDirZ, DEFAULT_THROW_SPEED);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Per-tick spring drive
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Advances the hold simulation by one tick.
     *
     * <p>The hold target is {@code eyePos + lookDir * HOLD_DISTANCE}. A
     * spring-damper drives the held body toward that point; the spring
     * acceleration is divided by the body's mass so heavy props lag behind
     * appropriately. If the body drifts more than {@link #MAX_HOLD_DISTANCE}
     * from the target (blocked by geometry), the hold breaks automatically.
     *
     * <p><b>Look direction must include pitch.</b> Pass the full 3D camera
     * look vector (sin(yaw)*cos(pitch), -sin(pitch), -cos(yaw)*cos(pitch)),
     * not the entity's body-forward vector which only encodes yaw.
     *
     * @param eyeX     camera eye world X.
     * @param eyeY     camera eye world Y.
     * @param eyeZ     camera eye world Z.
     * @param lookDirX full 3-D look direction X (normalised).
     * @param lookDirY full 3-D look direction Y (negative = looking down).
     * @param lookDirZ full 3-D look direction Z (normalised).
     * @return {@code true} if the hold is still active after this tick;
     *         {@code false} if distance-disconnect broke it.
     */
    public boolean tick(double eyeX, double eyeY, double eyeZ,
                        double lookDirX, double lookDirY, double lookDirZ) {
        if (heldBody == null) return false;

        float dt   = PhysicsConfig.FIXED_DT;
        float d    = PhysicsConfig.HOLD_DISTANCE;
        float k    = PhysicsConfig.MANIPULATION_SPRING_K;
        float c    = PhysicsConfig.MANIPULATION_DAMPER_C;
        float mass = heldBody.getMass();

        double targetX = eyeX + lookDirX * d;
        double targetY = eyeY + lookDirY * d;
        double targetZ = eyeZ + lookDirZ * d;

        double bx = heldBody.getPosition().getX();
        double by = heldBody.getPosition().getY();
        double bz = heldBody.getPosition().getZ();

        // ── Distance-disconnect check ────────────────────────────────────────
        double errX = targetX - bx;
        double errY = targetY - by;
        double errZ = targetZ - bz;
        double dist = Math.sqrt(errX*errX + errY*errY + errZ*errZ);
        if (dist > MAX_HOLD_DISTANCE) {
            release();
            LOG.debug("[PlayerManipulator] - Disconnect - dist={:.2f}", dist);
            return false;
        }

        // ── Spring-damper (mass-aware) ────────────────────────────────────────
        /*
         * F = err*K − vel*C
         * a = F / mass        ← dividing by mass gives weight feel
         * Δv = a * dt
         */
        double dvX = (errX * k - heldBody.velX * c) * dt / mass;
        double dvY = (errY * k - heldBody.velY * c) * dt / mass;
        double dvZ = (errZ * k - heldBody.velZ * c) * dt / mass;

        heldBody.velX += dvX;
        heldBody.velY += dvY;
        heldBody.velZ += dvZ;

        // Cap speed to prevent tunnelling when the gap is large
        double maxSpeed = PhysicsConfig.HOLD_DISTANCE * 14.0;
        double speed = Math.sqrt(heldBody.velX * heldBody.velX
                                + heldBody.velY * heldBody.velY
                                + heldBody.velZ * heldBody.velZ);
        if (speed > maxSpeed) {
            double scale = maxSpeed / speed;
            heldBody.velX *= scale;
            heldBody.velY *= scale;
            heldBody.velZ *= scale;
        }

        /*
         * Position is NOT advanced here. DynamicBody.step() runs later this
         * same tick (PhysicsWorld Phase 4) and integrates held bodies along
         * this velocity through the normal swept-AABB world collision path,
         * so a held object still physically collides with blocks instead of
         * clipping through them.
         */
        return true;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Accessors
    // ═══════════════════════════════════════════════════════════════════════

    public boolean isHolding()    { return heldBody != null; }
    public boolean isIdle()       { return heldBody == null; }
    public DynamicBody getHeld()  { return heldBody; }
}
