package engine.helios.physics;

import engine.helios.physics.jolt.CharacterController;
import engine.strata.core.util.Vec3d;
import engine.strata.core.util.math.AABB;
import engine.strata.core.world.SpatialObject;

// ===============================================================
// RigidBody
// ===============================================================

/**
 * A physics-enabled {@link SpatialObject} whose motion is resolved by Jolt.
 *
 * <p>This is the handle side of the entity/physics split. It holds the movement
 * intent an entity produces each tick &mdash; a desired velocity, a jump
 * request, gravity and clip flags, and a collision capsule size &mdash; while the
 * actual collision-correct integration is performed by a Jolt
 * {@link CharacterController}. The controller is attached when the body is
 * registered with the physics system and detached when it is removed, so a body
 * that is not (yet) registered still behaves sensibly: its intent is recorded but
 * no simulation occurs.
 *
 * <p>Compared with the previous hand-rolled integrator this class replaced, the
 * body no longer performs its own gravity, friction, or swept-AABB collision.
 * Those are Jolt's job now. What remains here is the small, stable surface the
 * entity layer already depends on: {@code velocity}, {@code noClip}, {@code jump},
 * {@code moveRelative}, the collision box, and mass. Keeping that surface intact
 * is what lets {@code Entity} and {@code PlayerEntity} stay almost unchanged
 * while their physics backend is swapped out wholesale.
 *
 * <p>Per-tick data flow, driven by {@code PhysicsManager}: the entity sets a
 * desired velocity (via {@link #moveRelative} or {@link #setVelocity}); the
 * manager pushes that intent into the controller, steps Jolt once, then reads the
 * resolved position back into this body's transform through
 * {@link #syncFromController()}.
 */
public abstract class RigidBody extends SpatialObject {

    // ═══════════════════════════════════════════════════════════════════════
    // Movement intent
    // ═══════════════════════════════════════════════════════════════════════

    /** Desired velocity in blocks/second; horizontal drives input, Y carries jumps. */
    protected Vec3d velocity = new Vec3d(0, 0, 0);

    /**
     * Retained for source compatibility with entity code that accumulates an
     * acceleration hint. It is not integrated here &mdash; Jolt owns integration
     * &mdash; but entities may still read and write it for their own logic.
     */
    protected Vec3d acceleration = new Vec3d(0, 0, 0);

    /** A pending jump request, consumed on the next physics push. */
    protected boolean jumpRequested = false;

    /** Upward launch speed in blocks/second applied when a jump is honoured. */
    protected float jumpSpeed = 0.0f;

    // ═══════════════════════════════════════════════════════════════════════
    // Physics properties
    // ═══════════════════════════════════════════════════════════════════════

    protected float mass = 1.0f;
    protected boolean onGround = false;
    protected boolean noClip = false;
    protected boolean hasGravity = true;
    protected boolean isCollidable = true;

    /** The collision box, expressed relative to the body's feet position. */
    protected AABB collisionBox;

    // ═══════════════════════════════════════════════════════════════════════
    // Jolt binding
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * The Jolt character resolving this body's motion, or {@code null} while the
     * body is not registered with a physics world.
     */
    private CharacterController controller;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Creates a body with a default humanoid collision box (0.6 wide, 1.8 tall).
     */
    public RigidBody() {
        this.collisionBox = new AABB(-0.3, 0.0, -0.3, 0.3, 1.8, 0.3);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Controller binding
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Attaches the Jolt character that will resolve this body's motion. Called by
     * the physics manager when the body is registered.
     *
     * @param controller the character controller, or {@code null} to detach.
     */
    public void attachController(CharacterController controller) {
        this.controller = controller;
    }

    /** @return the attached controller, or {@code null} if unregistered. */
    public CharacterController getController() {
        return controller;
    }

    /** @return {@code true} if this body is bound to a Jolt controller. */
    public boolean hasController() {
        return controller != null;
    }

    /**
     * Reads the resolved feet position out of the controller and into this
     * body's transform, and refreshes the ground flag. Called by the physics
     * manager after each simulation step. No-op when unbound.
     */
    public void syncFromController() {
        if (controller == null) {
            return;
        }
        getPosition().set(controller.positionX(), controller.positionY(), controller.positionZ());
        this.onGround = controller.isOnGround();
    }

    /**
     * Pushes this body's feet position into the controller, bypassing collision.
     * Used when an entity is teleported or spawned. No-op when unbound.
     */
    public void syncToController() {
        if (controller != null) {
            Vec3d p = getPosition();
            controller.teleport(p.getX(), p.getY(), p.getZ());
        }
    }

    /** Consumes and clears the pending jump request. */
    public boolean consumeJumpRequest() {
        boolean j = jumpRequested;
        jumpRequested = false;
        return j;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Tick
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Entities still override {@code tick()} for their own logic and call
     * {@code super.tick()}. Integration no longer happens here; it is performed
     * by the physics manager stepping Jolt. This override is intentionally a
     * no-op beyond the base class, kept so the call chain in subclasses stays
     * valid.
     */
    @Override
    public void tick() {
        super.tick();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Impulse / force helpers
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Records an acceleration hint. Retained for compatibility; not integrated
     * by this class.
     */
    public void applyForce(double fx, double fy, double fz) {
        acceleration = acceleration.add(fx / mass, fy / mass, fz / mass);
    }

    /** @see #applyForce(double, double, double) */
    public void applyForce(Vec3d force) {
        applyForce(force.getX(), force.getY(), force.getZ());
    }

    /** Adds directly to the desired velocity (an instantaneous change). */
    public void applyImpulse(double vx, double vy, double vz) {
        velocity = velocity.add(vx, vy, vz);
    }

    /** @see #applyImpulse(double, double, double) */
    public void applyImpulse(Vec3d impulse) {
        velocity = velocity.add(impulse.getX(), impulse.getY(), impulse.getZ());
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Bounding box
    // ═══════════════════════════════════════════════════════════════════════

    /** @return the world-space collision box at the body's current position. */
    public AABB getBoundingBox() {
        return collisionBox.offset(getPosition());
    }

    /** Sets the collision box from explicit local bounds. */
    public void setCollisionBox(double minX, double minY, double minZ,
                                double maxX, double maxY, double maxZ) {
        this.collisionBox = new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** Sets the collision box from width/height/depth. */
    public void setCollisionBox(double width, double height, double depth) {
        this.collisionBox = AABB.fromDimensions(width, height, depth);
    }

    /** @return the collision box in local space. */
    public AABB getCollisionBox() {
        return collisionBox;
    }

    public float getWidth() {
        return (float) collisionBox.getWidth();
    }

    public float getHeight() {
        return (float) collisionBox.getHeight();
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

    public void setVelocity(Vec3d velocity) {
        this.velocity = new Vec3d(velocity.getX(), velocity.getY(), velocity.getZ());
    }

    public Vec3d getAcceleration() {
        return acceleration;
    }

    public boolean isOnGround() {
        return onGround;
    }

    public void setOnGround(boolean onGround) {
        this.onGround = onGround;
    }

    public boolean hasGravity() {
        return hasGravity;
    }

    public void setGravity(boolean hasGravity) {
        this.hasGravity = hasGravity;
    }

    public boolean isNoClip() {
        return noClip;
    }

    public void setNoClip(boolean noClip) {
        this.noClip = noClip;
    }

    public boolean isCollidable() {
        return isCollidable;
    }

    public void setCollidable(boolean collidable) {
        this.isCollidable = collidable;
    }

    public float getMass() {
        return mass;
    }

    public void setMass(float mass) {
        this.mass = Math.max(0.1f, mass);
    }

    /** @return the pending jump launch speed. */
    public float getJumpSpeed() {
        return jumpSpeed;
    }
}
