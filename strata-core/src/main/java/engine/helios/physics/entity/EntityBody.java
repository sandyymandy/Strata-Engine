package engine.helios.physics.entity;

import engine.helios.physics.RigidBody;
import engine.helios.physics.material.PhysicsMaterialType;
import engine.strata.common.util.Vec3d;

// ===============================================================
// EntityBody
// ===============================================================

/**
 * The physics engine's representation of one living entity.
 *
 * <p>An {@code EntityBody} is created by {@link engine.helios.physics.PhysicsManager}
 * when an entity is registered and destroyed when it is unregistered. It holds
 * the physics state that the {@link CharacterSolver} reads and writes each tick,
 * and writes back to the {@link RigidBody} entity bridge at the end of the tick.
 *
 * <p><b>Position convention.</b> {@code posX}, {@code posY} and {@code posZ} are the world-space feet
 * position of the entity — the bottom of its collision box. The entity's AABB
 * spans from {@code (x - halfW, y, z - halfD)} to
 * {@code (x + halfW, y + height, z + halfD)}.
 *
 * <p><b>Velocity.</b> Horizontal velocity (X, Z) comes from entity movement
 * intent set each tick by AI or player input via {@link RigidBody#getVelocity()}.
 * Vertical velocity (Y) is owned by the physics engine — it accumulates gravity
 * and jump impulses and is reset on ground contact.
 */
public final class EntityBody {

    // ═══════════════════════════════════════════════════════════════════════
    // Identity
    // ═══════════════════════════════════════════════════════════════════════

    /** The entity-layer bridge this body drives. */
    final RigidBody entity;

    // ═══════════════════════════════════════════════════════════════════════
    // Position & velocity (physics-owned)
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * World-space feet position. The physics engine writes here each step;
     * {@link #syncOut()} copies it back to {@code entity.getPosition()}.
     */
    double posX, posY, posZ;

    /**
     * Physics-owned horizontal velocity in blocks/s. This is real momentum,
     * <em>not</em> the entity's input intent: {@link CharacterSolver}
     * accelerates it toward the intent each tick and decays it with friction
     * and drag, so it persists across ticks and gives the entity inertia.
     */
    double velX, velZ;

    /**
     * Physics-owned Y velocity in blocks/s. Gravity accumulates here;
     * landing zeroes it; jumping sets it to the jump impulse.
     */
    double velY;

    // ═══════════════════════════════════════════════════════════════════════
    // Mass (contact impulse resolution)
    // ═══════════════════════════════════════════════════════════════════════

    /** Entity mass in kg — heavy, so light props cannot shove the entity. */
    double mass = engine.helios.physics.core.PhysicsConfig.ENTITY_MASS;

    /** Precomputed reciprocal mass for impulse resolution. */
    double invMass = 1.0 / engine.helios.physics.core.PhysicsConfig.ENTITY_MASS;

    // ═══════════════════════════════════════════════════════════════════════
    // Shape parameters
    // ═══════════════════════════════════════════════════════════════════════

    /** Half-width (X extent) and half-depth (Z extent) of the collision box. */
    final double halfW;
    final double halfD;

    /** Full height of the collision box (feet to top). */
    final double height;

    // ═══════════════════════════════════════════════════════════════════════
    // Ground state
    // ═══════════════════════════════════════════════════════════════════════

    /** Written by {@link CharacterSolver} after each sweep. */
    GroundContact groundContact = GroundContact.NONE;

    // ═══════════════════════════════════════════════════════════════════════
    // Who steps this body
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Skipped by {@link engine.helios.physics.core.PhysicsWorld#step()} and stepped by its
     * owner instead. A player's body steps zero, one or several times a tick — once per
     * input consumed — so it cannot also be in the loop that steps everything exactly once.
     */
    private final boolean selfStepped;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Creates an entity body seeded from the entity's current position and
     * collision box.
     *
     * @param entity the entity-layer bridge.
     */
    public EntityBody(RigidBody entity) {
        this.entity = entity;

        Vec3d pos = entity.getPosition();
        this.posX = pos.getX();
        this.posY = pos.getY();
        this.posZ = pos.getZ();
        this.velY = 0.0;

        this.halfW  = entity.getCollisionBox().getWidth()  * 0.5;
        this.halfD  = entity.getCollisionBox().getWidth()  * 0.5;
        this.height = entity.getCollisionBox().getHeight();

        this.selfStepped = entity.isSelfStepped();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Sync
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Reads the entity's current feet position from the bridge. Called at the
     * start of each tick for noclip entities (whose position is set directly
     * by the entity layer) and after teleports.
     */
    public void syncIn() {
        Vec3d pos = entity.getPosition();
        this.posX = pos.getX();
        this.posY = pos.getY();
        this.posZ = pos.getZ();
    }

    /**
     * Writes the resolved feet position and ground state back to the entity
     * bridge. Called at the end of each physics tick.
     */
    public void syncOut() {
        entity.getPosition().set(posX, posY, posZ);
        entity.setOnGround(groundContact.grounded);
    }

    /**
     * Overwrites this body's whole physics state with an authority's answer.
     *
     * <p>Position alone is not a state to rewind to: a body moved to the server's feet
     * while keeping the velocity it predicted is corrected in position and wrong in its
     * derivative, so it re-diverges on the next step instead of converging.
     *
     * <p>The ground material is kept rather than reset — the authority sends none and the
     * solver re-probes it — and it ends in {@link #syncOut()}, because the body and the
     * bridge hold positions separately and setting one without the other is undone on the
     * next read.
     *
     * @param x world-space feet X.
     * @param y world-space feet Y.
     * @param z world-space feet Z.
     * @param vx real horizontal momentum X in blocks/s.
     * @param vy real vertical momentum in blocks/s.
     * @param vz real horizontal momentum Z in blocks/s.
     * @param grounded whether the authority had this body resting on a surface.
     */
    public void snapTo(double x, double y, double z,
                       double vx, double vy, double vz,
                       boolean grounded) {
        this.posX = x;
        this.posY = y;
        this.posZ = z;
        this.velX = vx;
        this.velY = vy;
        this.velZ = vz;
        this.groundContact = grounded
                ? new GroundContact(true, groundContact.material, y)
                : GroundContact.NONE;
        syncOut();
    }

    /**
     * Displaces this body's resolved position by the given offsets. Used by
     * the entity-vs-{@code DynamicBody} discrete contact resolution in
     * {@link engine.helios.physics.core.PhysicsWorld} to block the entity from
     * walking through a dynamic body without applying any bounce.
     */
    public void nudge(double dx, double dy, double dz) {
        posX += dx;
        posY += dy;
        posZ += dz;
    }

    /**
     * Adds a velocity impulse to this body. Used by contact resolution when a
     * heavy dynamic body transfers momentum into the entity.
     *
     * @param dvX velocity change X in blocks/s.
     * @param dvY velocity change Y in blocks/s.
     * @param dvZ velocity change Z in blocks/s.
     */
    public void applyImpulse(double dvX, double dvY, double dvZ) {
        velX += dvX;
        velY += dvY;
        velZ += dvZ;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Accessors
    // ═══════════════════════════════════════════════════════════════════════

    // Position accessors used by PhysicsWorld (across package boundary)
    public double getPosX() { return posX; }
    public double getPosY() { return posY; }
    public double getPosZ() { return posZ; }
    public engine.helios.physics.RigidBody getEntity() { return entity; }
    public double getHalfW()  { return halfW; }
    public double getHalfD()  { return halfD; }
    public double getHeight() { return height; }
    public double getVelX()   { return velX; }
    public double getVelY()   { return velY; }
    public double getVelZ()   { return velZ; }
    public double getMass()   { return mass; }
    public double getInvMass() { return invMass; }

    /** @see #selfStepped */
    public boolean isSelfStepped() {
        return selfStepped;
    }

    public boolean isNoClip() {
        return entity.isNoClip();
    }

    public boolean isOnGround() {
        return groundContact.grounded;
    }

    public PhysicsMaterialType getGroundMaterial() {
        return groundContact.material;
    }

    /** @return horizontal intent X from the entity layer (blocks/s). */
    public double intentVelX() {
        return entity.getVelocity().getX();
    }

    /** @return horizontal intent Z from the entity layer (blocks/s). */
    public double intentVelZ() {
        return entity.getVelocity().getZ();
    }

    public boolean consumeJumpRequest() {
        return entity.consumeJumpRequest();
    }

    public float jumpSpeed() {
        return entity.getJumpSpeed();
    }
}
