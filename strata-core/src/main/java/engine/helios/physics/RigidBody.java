package engine.helios.physics;

import engine.strata.core.util.Vec3d;
import engine.strata.core.util.math.AABB;
import engine.strata.core.world.SpatialObject;

// ===============================================================
// RigidBody
// ===============================================================

/**
 * The physics-facing base of every living entity.
 *
 * <p>This class is the data bridge between the entity layer and the custom
 * physics engine. It holds the movement intent an entity produces each tick
 * and the state the physics engine writes back after resolving the step.
 * The physics engine reads from and writes to these fields directly through
 * {@link PhysicsManager}.
 *
 * <p><b>Lifecycle per tick</b>
 * <ol>
 *   <li>Entity logic (AI, player input) sets {@link #velocity} (horizontal
 *       intent), and may set {@link #jumpRequested} / {@link #jumpSpeed}.</li>
 *   <li>{@link PhysicsManager#tick()} feeds this state into the engine's
 *       {@code EntityBody}, runs the simulation step, then writes the resolved
 *       position back into {@link #getPosition()} and updates
 *       {@link #onGround}.</li>
 *   <li>Rendering reads the updated position for interpolation.</li>
 * </ol>
 *
 * <p><b>What is NOT here</b> — gravity integration, friction, swept collision,
 * bounce logic, or any form of direct position integration. All of that is
 * performed by the physics engine's {@code CharacterSolver}. This class is
 * intentionally a thin data holder.
 */
public abstract class RigidBody extends SpatialObject {

    // ═══════════════════════════════════════════════════════════════════════
    // Movement intent  (written by entity logic; read by physics engine)
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Desired horizontal velocity in blocks/s, set by entity logic each tick.
     * The physics engine uses the X and Z components as movement intent and
     * ignores the Y component (gravity and jump are physics-owned).
     */
    protected Vec3d velocity = new Vec3d(0, 0, 0);

    /** {@code true} if the entity requested a jump this tick. Consumed once. */
    protected boolean jumpRequested = false;

    /** Upward launch speed in blocks/s applied when a jump is consumed. */
    protected float jumpSpeed = 0.0f;

    // ═══════════════════════════════════════════════════════════════════════
    // Control flags
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * When {@code true} the physics engine teleports the entity to wherever
     * entity logic positions it rather than running collision resolution.
     * Used for free-fly / debug noclip mode.
     */
    protected boolean noClip = false;

    // ═══════════════════════════════════════════════════════════════════════
    // Physics state  (written by physics engine; read by entity logic)
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * {@code true} while the entity is resting on a solid surface.
     * Written by the physics engine each tick after the sweep step.
     * Used by entity logic to decide whether jumping is legal.
     */
    protected boolean onGround = false;

    // ═══════════════════════════════════════════════════════════════════════
    // Collision shape  (read by physics engine on registration)
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * The entity's collision box in local (feet-based) space.
     * The physics engine reads width ({@link #getWidth()}) and height
     * ({@link #getHeight()}) when it creates the entity's physics body.
     * Defaults to a humanoid 0.6 × 1.8 block AABB.
     */
    protected AABB collisionBox = new AABB(-0.3, 0.0, -0.3, 0.3, 1.8, 0.3);

    // ═══════════════════════════════════════════════════════════════════════
    // Tick
    // ═══════════════════════════════════════════════════════════════════════

    @Override
    public void tick() {
        super.tick();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Velocity / state accessors
    // ═══════════════════════════════════════════════════════════════════════

    public Vec3d getVelocity() {
        return velocity;
    }

    public void setVelocity(double x, double y, double z) {
        this.velocity = new Vec3d(x, y, z);
    }

    public void setVelocity(Vec3d v) {
        this.velocity = new Vec3d(v.getX(), v.getY(), v.getZ());
    }

    public boolean isOnGround() {
        return onGround;
    }

    /** Called by the physics engine after each step to report ground state. */
    public void setOnGround(boolean onGround) {
        this.onGround = onGround;
    }

    public boolean isNoClip() {
        return noClip;
    }

    public void setNoClip(boolean noClip) {
        this.noClip = noClip;
    }

    /** @return the pending jump launch speed. */
    public float getJumpSpeed() {
        return jumpSpeed;
    }

    /**
     * Consumes the pending jump request, clearing it so it fires at most once.
     *
     * @return {@code true} if a jump was pending this tick.
     */
    public boolean consumeJumpRequest() {
        boolean j = jumpRequested;
        jumpRequested = false;
        return j;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Collision box
    // ═══════════════════════════════════════════════════════════════════════

    /** @return the world-space bounding box at the entity's current position. */
    public AABB getBoundingBox() {
        return collisionBox.offset(getPosition());
    }

    /** @return the local-space collision box. */
    public AABB getCollisionBox() {
        return collisionBox;
    }

    /** Sets the collision box from explicit local-space bounds. */
    public void setCollisionBox(double minX, double minY, double minZ,
                                double maxX, double maxY, double maxZ) {
        this.collisionBox = new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** @return the collision box width (X span). */
    public float getWidth() {
        return (float) collisionBox.getWidth();
    }

    /** @return the collision box height (Y span). */
    public float getHeight() {
        return (float) collisionBox.getHeight();
    }
}
