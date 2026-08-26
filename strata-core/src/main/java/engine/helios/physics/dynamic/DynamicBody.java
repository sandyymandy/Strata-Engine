package engine.helios.physics.dynamic;

import engine.helios.physics.core.PhysicsConfig;
import engine.helios.physics.material.PhysicsMaterialType;
import engine.helios.physics.voxel.BlockShapeCache;
import engine.helios.physics.voxel.SurfaceMaterialProbe;
import engine.strata.common.util.math.AABB;
import engine.strata.common.world.SpatialObject;
import engine.strata.common.world.World;

import java.util.List;
import java.util.UUID;

// ===============================================================
// DynamicBody
// ===============================================================

/**
 * A standalone physics rigid body — a dropped item, a ball, a crate — driven
 * entirely by the physics engine each tick.
 *
 * <p>Extends {@link SpatialObject} so every 3D object in the world shares the
 * same Transform-based position, rotation, and scale contract. Position is
 * stored in the inherited {@link #getPosition()} Vec3d and is the world-space
 * <em>centre of mass</em> of the body. Rotation is updated each tick from
 * angular velocity so dropped items tumble visually.
 *
 * <p>Velocity is kept as raw doubles rather than a Vec3d object to avoid
 * allocating a new object inside the tight integration loop. The physics engine
 * reads and writes these fields directly; game code should use
 * {@link #applyImpulse} to kick a body rather than setting them directly.
 *
 * <p>See the architecture document for the full interaction matrix between
 * DynamicBody, EntityBody, and the world.
 */
public final class DynamicBody extends SpatialObject {

    // ═══════════════════════════════════════════════════════════════════════
    // Identity
    // ═══════════════════════════════════════════════════════════════════════

    private final UUID id;

    // ═══════════════════════════════════════════════════════════════════════
    // Velocity  (double precision; position in parent SpatialObject.transform)
    // ═══════════════════════════════════════════════════════════════════════

    /** Linear velocity X in blocks/s. */
    double velX;
    /** Linear velocity Y in blocks/s. */
    double velY;
    /** Linear velocity Z in blocks/s. */
    double velZ;

    /** Angular velocity in radians/s — drives visual tumbling. */
    double angVelX, angVelY, angVelZ;

    // ═══════════════════════════════════════════════════════════════════════
    // Collision shape (body-local, centred at origin = centre of mass)
    // ═══════════════════════════════════════════════════════════════════════

    final double halfW;
    final double halfH;
    final double halfD;

    // ═══════════════════════════════════════════════════════════════════════
    // State flags
    // ═══════════════════════════════════════════════════════════════════════

    private boolean onGround;

    /** Material of the block directly under this body. */
    PhysicsMaterialType groundMaterial = PhysicsMaterialType.SOLID;

    /** {@code true} while the PlayerManipulator is driving this body. */
    boolean held;

    final SleepTracker sleepTracker = new SleepTracker();

    // ═══════════════════════════════════════════════════════════════════════
    // Game-layer attachment
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Untyped game-layer data attached at spawn. For dropped items this holds
     * the {@link engine.strata.common.item.ItemStack}. The physics engine never
     * reads this field.
     */
    private Object userData;

    /**
     * Optional custom interaction behaviour. When non-null, the
     * {@link engine.strata.common.interaction.InteractionManager} calls
     * {@link Interactable#onInteract} instead of the default pickup.
     */
    private Interactable interactable;

    /** Mass in physics units — affects spring lag in the hold system. Default 1 kg. */
    private float mass = 1.0f;

    /** Precomputed 1/mass; updated by {@link #setMass(float)}. */
    private float invMass = 1.0f;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction  (package-private — use DynamicBodyManager.spawn)
    // ═══════════════════════════════════════════════════════════════════════

    DynamicBody(UUID id,
                double posX, double posY, double posZ,
                double velX, double velY, double velZ,
                double halfW, double halfH, double halfD,
                Object userData) {
        this.id     = id;
        this.velX   = velX;  this.velY = velY;  this.velZ = velZ;
        this.halfW  = halfW; this.halfH = halfH; this.halfD = halfD;
        this.userData = userData;
        setPosition(posX, posY, posZ);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Integration
    // ═══════════════════════════════════════════════════════════════════════

    /** Advances this body by one fixed timestep. */
    void step(BlockShapeCache cache, World world) {
        if (held) {
            /*
             * The body stays fully collidable while held — PlayerManipulator
             * only drives velX/velY/velZ via its spring-damper; the sweep
             * here still resolves against world geometry so a held object
             * cannot clip through blocks.
             */
            sleepTracker.wake();
            stepHeld(cache);
            return;
        }

        double speed = Math.sqrt(velX*velX + velY*velY + velZ*velZ);
        sleepTracker.update(speed);
        if (sleepTracker.isSleeping()) return;

        float dt = PhysicsConfig.FIXED_DT;
        double px = getPosition().getX();
        double py = getPosition().getY();
        double pz = getPosition().getZ();

        // Gravity + air drag
        velY -= PhysicsConfig.GRAVITY * dt;
        if (velY < -PhysicsConfig.MAX_FALL_SPEED) velY = -PhysicsConfig.MAX_FALL_SPEED;
        double drag = 1.0 - PhysicsConfig.AIR_DRAG * dt;
        velX *= drag; velZ *= drag;

        // X sweep
        double dx = velX * dt;
        if (dx != 0.0) {
            double safe = sweepX(px, py, pz, dx, cache);
            px += safe;
            if (Math.abs(safe) < Math.abs(dx) - PhysicsConfig.SKIN_WIDTH) velX = 0.0;
        }

        // Z sweep
        double dz = velZ * dt;
        if (dz != 0.0) {
            double safe = sweepZ(px, py, pz, dz, cache);
            pz += safe;
            if (Math.abs(safe) < Math.abs(dz) - PhysicsConfig.SKIN_WIDTH) velZ = 0.0;
        }

        // Y sweep
        double dy = velY * dt;
        onGround = false;
        if (dy != 0.0) {
            double safe = sweepY(px, py, pz, dy, cache);
            py += safe;
            if (Math.abs(safe) < Math.abs(dy) - PhysicsConfig.SKIN_WIDTH) {
                if (dy < 0.0) { onGround = true; handleLanding(px, py, pz, world); }
                velY = 0.0;
            }
        }

        // Ground friction — Coulomb (μ·g deceleration, speed-independent)
        if (onGround) {
            double hSpeed = Math.sqrt(velX*velX + velZ*velZ);
            if (hSpeed > 1e-6) {
                double decel = groundMaterial.friction() * PhysicsConfig.GRAVITY
                             * PhysicsConfig.FRICTION_SCALE;
                double newSpeed = Math.max(0.0, hSpeed - decel * dt);
                double scale = newSpeed / hSpeed;
                velX *= scale; velZ *= scale;
            } else {
                velX = 0.0; velZ = 0.0;
            }
        }

        // Integrate orientation from angular velocity
        float ox = (float)(angVelX * dt);
        float oy = (float)(angVelY * dt);
        float oz = (float)(angVelZ * dt);
        if (ox != 0 || oy != 0 || oz != 0) {
            getRotation().rotateXYZ(ox, oy, oz);
        }

        setPosition(px, py, pz);
    }

    /**
     * Integrates a held body along the manipulator's spring-damper velocity,
     * running the same swept-AABB world collision as free integration but
     * skipping gravity, drag, friction, and sleep — the hold spring supplies
     * all motion while the player is carrying the body.
     */
    private void stepHeld(BlockShapeCache cache) {
        float dt = PhysicsConfig.FIXED_DT;
        double px = getPosition().getX();
        double py = getPosition().getY();
        double pz = getPosition().getZ();

        double dx = velX * dt;
        if (dx != 0.0) {
            double safe = sweepX(px, py, pz, dx, cache);
            px += safe;
            if (Math.abs(safe) < Math.abs(dx) - PhysicsConfig.SKIN_WIDTH) velX = 0.0;
        }

        double dz = velZ * dt;
        if (dz != 0.0) {
            double safe = sweepZ(px, py, pz, dz, cache);
            pz += safe;
            if (Math.abs(safe) < Math.abs(dz) - PhysicsConfig.SKIN_WIDTH) velZ = 0.0;
        }

        double dy = velY * dt;
        if (dy != 0.0) {
            double safe = sweepY(px, py, pz, dy, cache);
            py += safe;
            if (Math.abs(safe) < Math.abs(dy) - PhysicsConfig.SKIN_WIDTH) velY = 0.0;
        }

        setPosition(px, py, pz);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Sweep helpers
    // ═══════════════════════════════════════════════════════════════════════

    private double sweepX(double px, double py, double pz, double dx, BlockShapeCache cache) {
        List<AABB> candidates = cache.getInRegion(
                px - halfW + Math.min(0.0, dx), py - halfH, pz - halfD,
                px + halfW + Math.max(0.0, dx), py + halfH, pz + halfD);
        double best = dx;
        for (AABB b : candidates) {
            if (py + halfH <= b.getMin().getY() || py - halfH >= b.getMax().getY()) continue;
            if (pz + halfD <= b.getMin().getZ() || pz - halfD >= b.getMax().getZ()) continue;
            if (dx > 0) { double g = b.getMin().getX()-(px+halfW); if (g<best) best=Math.max(0,g-PhysicsConfig.SKIN_WIDTH); }
            else        { double g = b.getMax().getX()-(px-halfW); if (g>best) best=Math.min(0,g+PhysicsConfig.SKIN_WIDTH); }
        }
        return best;
    }

    private double sweepZ(double px, double py, double pz, double dz, BlockShapeCache cache) {
        List<AABB> candidates = cache.getInRegion(
                px - halfW, py - halfH, pz - halfD + Math.min(0.0, dz),
                px + halfW, py + halfH, pz + halfD + Math.max(0.0, dz));
        double best = dz;
        for (AABB b : candidates) {
            if (py + halfH <= b.getMin().getY() || py - halfH >= b.getMax().getY()) continue;
            if (px + halfW <= b.getMin().getX() || px - halfW >= b.getMax().getX()) continue;
            if (dz > 0) { double g = b.getMin().getZ()-(pz+halfD); if (g<best) best=Math.max(0,g-PhysicsConfig.SKIN_WIDTH); }
            else        { double g = b.getMax().getZ()-(pz-halfD); if (g>best) best=Math.min(0,g+PhysicsConfig.SKIN_WIDTH); }
        }
        return best;
    }

    private double sweepY(double px, double py, double pz, double dy, BlockShapeCache cache) {
        List<AABB> candidates = cache.getInRegion(
                px - halfW, py - halfH + Math.min(0.0, dy), pz - halfD,
                px + halfW, py + halfH + Math.max(0.0, dy), pz + halfD);
        double best = dy;
        for (AABB b : candidates) {
            if (px + halfW <= b.getMin().getX() || px - halfW >= b.getMax().getX()) continue;
            if (pz + halfD <= b.getMin().getZ() || pz - halfD >= b.getMax().getZ()) continue;
            if (dy < 0) { double g = b.getMax().getY()-(py-halfH); if (g>best) best=Math.min(0,g+PhysicsConfig.SKIN_WIDTH); }
            else        { double g = b.getMin().getY()-(py+halfH); if (g<best) best=Math.max(0,g-PhysicsConfig.SKIN_WIDTH); }
        }
        return best;
    }

    private void handleLanding(double px, double py, double pz, World world) {
        groundMaterial = SurfaceMaterialProbe.probe(px, py - halfH, pz, halfW, halfD, world);
        if (groundMaterial.isBouncy() && Math.abs(velY) > PhysicsConfig.BOUNCE_MIN_SPEED) {
            velY = -velY * groundMaterial.restitution();
            angVelX = (Math.random()-0.5)*4; angVelZ = (Math.random()-0.5)*4;
            sleepTracker.wake();
            onGround = false;
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Contact push-out (collision-clamped)
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Displaces this body by {@code (dx, dy, dz)} but clamped against world
     * geometry, so a contact resolution can separate the body from an entity
     * without shoving it through solid blocks.
     *
     * <p>Each axis is swept exactly as during normal integration; the body
     * stops at the first block face it would otherwise penetrate. The body is
     * woken so it re-settles under gravity after being moved.
     *
     * @param dx    desired X displacement in blocks.
     * @param dy    desired Y displacement in blocks.
     * @param dz    desired Z displacement in blocks.
     * @param cache the block shape cache to collide against.
     */
    public void pushOut(double dx, double dy, double dz, BlockShapeCache cache) {
        double px = getPosition().getX();
        double py = getPosition().getY();
        double pz = getPosition().getZ();

        if (dx != 0.0) px += sweepX(px, py, pz, dx, cache);
        if (dz != 0.0) pz += sweepZ(px, py, pz, dz, cache);
        if (dy != 0.0) py += sweepY(px, py, pz, dy, cache);

        setPosition(px, py, pz);
        sleepTracker.wake();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // External impulse
    // ═══════════════════════════════════════════════════════════════════════

    /** Adds velocity to this body and wakes it from sleep. */
    public void applyImpulse(double dvX, double dvY, double dvZ) {
        velX += dvX; velY += dvY; velZ += dvZ;
        sleepTracker.wake();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Accessors
    // ═══════════════════════════════════════════════════════════════════════

    public UUID getId()         { return id; }
    public double getHalfW()    { return halfW; }
    public double getHalfH()    { return halfH; }
    public double getHalfD()    { return halfD; }
    public double getVelX()     { return velX; }
    public double getVelY()     { return velY; }
    public double getVelZ()     { return velZ; }
    public boolean isOnGround() { return onGround; }
    public boolean isSleeping() { return sleepTracker.isSleeping(); }
    public boolean isHeld()     { return held; }
    public Object getUserData() { return userData; }
    public void setUserData(Object data) { this.userData = data; }
    public Interactable getInteractable() { return interactable; }
    public void setInteractable(Interactable i) { this.interactable = i; }
    public float getMass() { return mass; }
    public float getInvMass() { return invMass; }
    public void setMass(float m) {
        this.mass = Math.max(0.001f, m);
        this.invMass = 1.0f / this.mass;
    }

    /** Returns the world-space AABB of this body at its current position. */
    public AABB getWorldAABB() {
        double px = getPosition().getX();
        double py = getPosition().getY();
        double pz = getPosition().getZ();
        return new AABB(px-halfW, py-halfH, pz-halfD, px+halfW, py+halfH, pz+halfD);
    }
}
