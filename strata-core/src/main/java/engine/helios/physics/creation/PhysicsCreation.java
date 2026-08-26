package engine.helios.physics.creation;

import engine.helios.physics.core.PhysicsConfig;
import engine.helios.physics.voxel.BlockShapeCache;
import engine.strata.common.util.math.AABB;
import engine.strata.common.world.SpatialObject;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// ===============================================================
// PhysicsCreation
// ===============================================================

/**
 * A player-built block grid that acts as a single unified rigid body with full
 * 6-DOF dynamics — the foundation for vehicles, ships, and movable structures.
 *
 * <p>Extends {@link SpatialObject} so position (centre of mass, double
 * precision) and orientation live in the inherited Transform, consistent with
 * every other 3D object in the world.
 *
 * <p><b>Dynamics.</b> Linear velocity and angular velocity are maintained as
 * raw doubles. Gravity acts on the creation as a whole (applied to
 * {@link #velY}). Forces from {@link CreationForceApplicator}s (thrust, lift,
 * fans) are accumulated before the integration step.
 *
 * <p><b>Inertia.</b> The {@link CreationInertia} tensor is recomputed
 * whenever blocks are added or removed via {@link #rebuild()}. Angular impulses
 * use the diagonal approximation; for compact vehicle shapes this is accurate
 * to within a few percent.
 *
 * <p><b>Collision.</b> {@link CreationSolver} handles all contacts. From the
 * perspective of entities, creation blocks are just more AABBs in the world;
 * the creation receives the corresponding equal-and-opposite impulse.
 */
public final class PhysicsCreation extends SpatialObject {

    // ═══════════════════════════════════════════════════════════════════════
    // Identity
    // ═══════════════════════════════════════════════════════════════════════

    private final UUID id;

    // ═══════════════════════════════════════════════════════════════════════
    // Velocity (double, same precision as entity physics)
    // ═══════════════════════════════════════════════════════════════════════

    double velX, velY, velZ;
    double angVelX, angVelY, angVelZ;  // radians/s in world space

    // ═══════════════════════════════════════════════════════════════════════
    // Mass & inertia (recomputed on rebuild)
    // ═══════════════════════════════════════════════════════════════════════

    private double totalMass;
    private double invMass;
    private final CreationInertia inertia = new CreationInertia();

    // ═══════════════════════════════════════════════════════════════════════
    // Block data
    // ═══════════════════════════════════════════════════════════════════════

    private final List<CreationBlock> blocks = new ArrayList<>();

    /**
     * Subset of {@link #blocks} that are on the surface of the creation
     * (i.e. have at least one exposed face). Only surface blocks participate in
     * collision tests, halving the average number of narrow-phase queries for
     * solid structures.
     */
    private final List<CreationBlock> surfaceBlocks = new ArrayList<>();

    /**
     * Centre of mass in creation-local block-grid space. Computed by
     * {@link #rebuild()} from the block masses; used by {@link CreationInertia}
     * and the force applicators.
     */
    private double comLocalX, comLocalY, comLocalZ;

    // ═══════════════════════════════════════════════════════════════════════
    // Force applicators
    // ═══════════════════════════════════════════════════════════════════════

    private final Map<CreationBlock, CreationForceApplicator> forceApplicators =
            new IdentityHashMap<>();

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    public PhysicsCreation(UUID id) {
        this.id = id;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Block management
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Adds a block to the creation and triggers a rebuild of mass, inertia,
     * and the surface-block list.
     *
     * @param block the block to add.
     */
    public void addBlock(CreationBlock block) {
        blocks.add(block);
        rebuild();
    }

    /**
     * Removes a block from the creation and triggers a rebuild.
     *
     * @param block the block to remove.
     */
    public void removeBlock(CreationBlock block) {
        blocks.remove(block);
        forceApplicators.remove(block);
        rebuild();
    }

    /**
     * Recomputes the centre of mass, total mass, inertia tensor, and the
     * surface-block subset. Call after any block change. Expensive — do not
     * call per tick.
     */
    public void rebuild() {
        if (blocks.isEmpty()) {
            totalMass = 0;
            invMass   = 0;
            surfaceBlocks.clear();
            return;
        }

        // ── Centre of mass ─────────────────────────────────────────────────
        double mx = 0, my = 0, mz = 0, totalM = 0;
        for (CreationBlock cb : blocks) {
            double m  = cb.mass();
            mx += (cb.localPos().getX() + 0.5) * m;
            my += (cb.localPos().getY() + 0.5) * m;
            mz += (cb.localPos().getZ() + 0.5) * m;
            totalM += m;
        }
        totalMass = totalM;
        invMass   = (totalM > 1e-12) ? 1.0 / totalM : 0.0;
        comLocalX = mx / totalM;
        comLocalY = my / totalM;
        comLocalZ = mz / totalM;

        // ── Inertia tensor ─────────────────────────────────────────────────
        inertia.compute(blocks, comLocalX, comLocalY, comLocalZ);

        // ── Surface blocks (no interior culling for now — full set) ────────
        surfaceBlocks.clear();
        surfaceBlocks.addAll(blocks);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Integration
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Advances this creation by one fixed timestep.
     * Forces from applicators are gathered, gravity added, velocities
     * integrated, and orientation updated from angular velocity.
     *
     * @param cache the block shape cache (read-only for collision — collision
     *              resolution is handled by {@link CreationSolver} in Phase 5).
     */
    public void step(BlockShapeCache cache) {
        if (totalMass < 1e-12) return;

        float dt = PhysicsConfig.FIXED_DT;

        // ── Force applicators ─────────────────────────────────────────────
        double fAccX = 0, fAccY = 0, fAccZ = 0;
        double tAccX = 0, tAccY = 0, tAccZ = 0;

        for (Map.Entry<CreationBlock, CreationForceApplicator> entry : forceApplicators.entrySet()) {
            CreationBlock cb = entry.getKey();
            double[] localForce = entry.getValue().computeForce(cb, this, dt);
            /*
             * Rotate local force to world space using the creation's orientation
             * quaternion, then accumulate linear force and torque.
             */
            float[] worldForce = rotateLocalToWorld(
                    (float) localForce[0], (float) localForce[1], (float) localForce[2]);
            fAccX += worldForce[0];
            fAccY += worldForce[1];
            fAccZ += worldForce[2];

            // Torque = r × F  where r = block offset from COM in world space
            double rx = (cb.localPos().getX() + 0.5 - comLocalX);
            double ry = (cb.localPos().getY() + 0.5 - comLocalY);
            double rz = (cb.localPos().getZ() + 0.5 - comLocalZ);
            float[] wr = rotateLocalToWorld((float) rx, (float) ry, (float) rz);
            tAccX += wr[1] * worldForce[2] - wr[2] * worldForce[1];
            tAccY += wr[2] * worldForce[0] - wr[0] * worldForce[2];
            tAccZ += wr[0] * worldForce[1] - wr[1] * worldForce[0];
        }

        // ── Gravity ───────────────────────────────────────────────────────
        fAccY -= PhysicsConfig.GRAVITY * totalMass;

        // ── Linear integration ────────────────────────────────────────────
        velX += fAccX * invMass * dt;
        velY += fAccY * invMass * dt;
        velZ += fAccZ * invMass * dt;

        if (velY < -PhysicsConfig.MAX_FALL_SPEED) velY = -PhysicsConfig.MAX_FALL_SPEED;

        setPosition(getPosition().getX() + velX * dt,
                    getPosition().getY() + velY * dt,
                    getPosition().getZ() + velZ * dt);

        // ── Angular integration ───────────────────────────────────────────
        angVelX += tAccX * inertia.invIxx * dt;
        angVelY += tAccY * inertia.invIyy * dt;
        angVelZ += tAccZ * inertia.invIzz * dt;

        float ox = (float)(angVelX * dt);
        float oy = (float)(angVelY * dt);
        float oz = (float)(angVelZ * dt);
        if (ox != 0 || oy != 0 || oz != 0) {
            getRotation().rotateXYZ(ox, oy, oz);
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // World-space block geometry
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Returns the world-space AABB of the creation's full bounding box.
     * Used by the broad phase and by entity character solvers.
     */
    public AABB getWorldAABB() {
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE, minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;
        double px = getPosition().getX(), py = getPosition().getY(), pz = getPosition().getZ();
        for (CreationBlock cb : surfaceBlocks) {
            for (AABB local : cb.localShapes()) {
                double[] wMin = blockLocalToWorld(
                        local.getMin().getX() + cb.localPos().getX(),
                        local.getMin().getY() + cb.localPos().getY(),
                        local.getMin().getZ() + cb.localPos().getZ(), px, py, pz);
                double[] wMax = blockLocalToWorld(
                        local.getMax().getX() + cb.localPos().getX(),
                        local.getMax().getY() + cb.localPos().getY(),
                        local.getMax().getZ() + cb.localPos().getZ(), px, py, pz);
                minX = Math.min(minX, Math.min(wMin[0], wMax[0]));
                minY = Math.min(minY, Math.min(wMin[1], wMax[1]));
                minZ = Math.min(minZ, Math.min(wMin[2], wMax[2]));
                maxX = Math.max(maxX, Math.max(wMin[0], wMax[0]));
                maxY = Math.max(maxY, Math.max(wMin[1], wMax[1]));
                maxZ = Math.max(maxZ, Math.max(wMin[2], wMax[2]));
            }
        }
        return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Force applicators
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Registers a force applicator for a specific block.
     *
     * @param block     the block the force is applied to.
     * @param applicator the force producer (e.g. a thrust engine).
     */
    public void addForceApplicator(CreationBlock block, CreationForceApplicator applicator) {
        forceApplicators.put(block, applicator);
    }

    /** Removes the force applicator registered for {@code block}. */
    public void removeForceApplicator(CreationBlock block) {
        forceApplicators.remove(block);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Impulse application (called by CreationSolver)
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Applies a linear + angular impulse at a contact point. Used by
     * {@link CreationSolver} after resolving a collision manifold.
     *
     * @param jX, jY, jZ   impulse vector in world space.
     * @param rX, rY, rZ   contact point relative to the creation's COM (world space).
     */
    void applyImpulse(double jX, double jY, double jZ,
                      double rX, double rY, double rZ) {
        velX += jX * invMass;
        velY += jY * invMass;
        velZ += jZ * invMass;
        angVelX += (rY * jZ - rZ * jY) * inertia.invIxx;
        angVelY += (rZ * jX - rX * jZ) * inertia.invIyy;
        angVelZ += (rX * jY - rY * jX) * inertia.invIzz;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Helpers
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Rotates a creation-local vector to world space using the current
     * orientation quaternion. Returns a single-allocation float[3].
     */
    private float[] rotateLocalToWorld(float lx, float ly, float lz) {
        org.joml.Vector3f v = getRotation().transform(new org.joml.Vector3f(lx, ly, lz));
        return new float[]{ v.x, v.y, v.z };
    }

    private double[] blockLocalToWorld(double lx, double ly, double lz,
                                       double px, double py, double pz) {
        float[] rot = rotateLocalToWorld((float)(lx - comLocalX),
                                         (float)(ly - comLocalY),
                                         (float)(lz - comLocalZ));
        return new double[]{ px + rot[0], py + rot[1], pz + rot[2] };
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Accessors
    // ═══════════════════════════════════════════════════════════════════════

    public UUID getId()                           { return id; }
    public double getTotalMass()                  { return totalMass; }
    public List<CreationBlock> getBlocks()        { return java.util.Collections.unmodifiableList(blocks); }
    public List<CreationBlock> getSurfaceBlocks() { return java.util.Collections.unmodifiableList(surfaceBlocks); }
    public double getVelX()                       { return velX; }
    public double getVelY()                       { return velY; }
    public double getVelZ()                       { return velZ; }
    public double getComLocalX()                  { return comLocalX; }
    public double getComLocalY()                  { return comLocalY; }
    public double getComLocalZ()                  { return comLocalZ; }
}
