package engine.helios.physics.core;

import engine.helios.physics.broad.CandidatePairBuffer;
import engine.helios.physics.creation.CreationSolver;
import engine.helios.physics.creation.PhysicsCreation;
import engine.helios.physics.broad.SpatialHashGrid;
import engine.helios.physics.dynamic.DynamicBodyManager;
import engine.helios.physics.dynamic.PlayerManipulator;
import engine.helios.physics.threading.BodyPartition;
import engine.helios.physics.threading.PhysicsExecutor;
import engine.helios.physics.entity.CharacterSolver;
import engine.helios.physics.entity.EntityBody;
import engine.helios.physics.voxel.BlockShapeCache;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.World;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// PhysicsWorld
// ===============================================================

/**
 * The per-{@link World} physics step driver.
 *
 * <p>PhysicsWorld owns the shared state that survives between ticks — the
 * {@link BlockShapeCache}, the list of active {@link EntityBody} objects —
 * and implements the step pipeline described in the architecture document.
 *
 * <p><b>Current implementation: Phases B–D (single-threaded).</b>
 * The broad-phase, narrow-phase, and constraint-solver phases described in the
 * architecture are currently sequential stubs. Phase E will introduce the
 * {@code PhysicsExecutor} and {@code BodyPartition} layers that parallelise
 * phases 2, 3, 4, and 6 across a thread pool. The pipeline structure already
 * reflects the final parallel design so the threading layer can be slotted in
 * without restructuring the step method.
 *
 * <p><b>Step pipeline</b>
 * <ol>
 *   <li>Phase 1 (main): Update the block shape cache window around all bodies.</li>
 *   <li>Phase 2 (parallel-ready): Broad phase — stub until Phase E.</li>
 *   <li>Phase 3 (parallel-ready): Integrate entity bodies via {@link CharacterSolver}.</li>
 *   <li>Phase 4 (parallel-ready): Narrow phase — dynamic bodies, stub until Phase F.</li>
 *   <li>Phase 5 (main): Constraint solve — stub until Phase F.</li>
 *   <li>Phase 6 (parallel-ready): Position correction — stub until Phase F.</li>
 *   <li>Phase 7 (main): Sync resolved positions back to entity transforms.</li>
 * </ol>
 */
public final class PhysicsWorld {

    private static final Logger LOG = CoreLogger.get(PhysicsWorld.class);

    // ═══════════════════════════════════════════════════════════════════════
    // Owned state
    // ═══════════════════════════════════════════════════════════════════════

    private final World world;
    private final BlockShapeCache blockCache;
    private final List<EntityBody> entityBodies = new ArrayList<>();
    private final DynamicBodyManager dynamicBodies;
    private final PlayerManipulator manipulator = new PlayerManipulator();
    private final PhysicsExecutor executor;
    private final BodyPartition partition;
    private final SpatialHashGrid broadPhase = new SpatialHashGrid();
    private final CandidatePairBuffer candidatePairs = new CandidatePairBuffer();
    private final java.util.List<PhysicsCreation> creations = new ArrayList<>();

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    public PhysicsWorld(World world) {
        this.world        = world;
        this.blockCache    = new BlockShapeCache(world);
        this.dynamicBodies = new DynamicBodyManager(world);
        this.executor      = new PhysicsExecutor();
        this.partition     = new BodyPartition(executor.workerCount());
        LOG.info("[PhysicsWorld] - Init - Custom physics world ready ({} workers)",
                executor.workerCount());
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Body management
    // ═══════════════════════════════════════════════════════════════════════

    public EntityBody addEntity(engine.helios.physics.RigidBody entity) {
        EntityBody body = new EntityBody(entity);
        entityBodies.add(body);
        return body;
    }

    public void removeEntity(engine.helios.physics.RigidBody entity) {
        entityBodies.removeIf(b -> b.getEntity() == entity);
    }

    public void addCreation(PhysicsCreation creation) {
        creations.add(creation);
    }

    public void removeCreation(PhysicsCreation creation) {
        creations.remove(creation);
    }

    public java.util.List<PhysicsCreation> getCreations() {
        return java.util.Collections.unmodifiableList(creations);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Step pipeline
    // ═══════════════════════════════════════════════════════════════════════

    /** Advances the simulation by one fixed tick. */
    public void step() {

        // ── Phase 1: Update block shape cache window ─────────────────────────
        boolean firstBody = true;
        for (EntityBody body : entityBodies) {
            if (firstBody) {
                blockCache.setWindow(body.getPosX(), body.getPosY(), body.getPosZ());
                firstBody = false;
            } else {
                blockCache.expandWindow(body.getPosX(), body.getPosY(), body.getPosZ());
            }
        }
        for (PhysicsCreation c : creations) {
            blockCache.expandWindow(c.getPosition().getX(), c.getPosition().getY(), c.getPosition().getZ());
        }
        blockCache.evictOutOfWindow();

        // ── Phase 2: Broad phase (stub — Phase E) ────────────────────────────
        /*
         * Phase E will partition bodies into spatial regions and emit candidate
         * pairs for the narrow phase. Not needed for entity-only physics yet.
         */

        // ── Phase 3: Parallel entity body integration ────────────────────────
        if (!entityBodies.isEmpty()) {
            double minX = entityBodies.stream().mapToDouble(EntityBody::getPosX).min().orElse(0);
            double maxX = entityBodies.stream().mapToDouble(EntityBody::getPosX).max().orElse(0);
            partition.assign(entityBodies, minX - 1, maxX + 1);

            java.util.List<Runnable> tasks = new java.util.ArrayList<>();
            for (int p = 0; p < partition.count(); p++) {
                final java.util.List<EntityBody> slot = partition.getPartition(p);
                if (!slot.isEmpty()) {
                    tasks.add(() -> { for (EntityBody b : slot) CharacterSolver.step(b, blockCache, world); });
                }
            }
            executor.invokeAll(tasks);
            // Boundary bodies (near partition edges) run sequentially
            for (EntityBody b : partition.getBoundary()) {
                CharacterSolver.step(b, blockCache, world);
            }
        }

        // ── Phase 4: Dynamic body integration + broad phase ──────────────────
        java.util.List<engine.helios.physics.dynamic.DynamicBody> dynList =
                new java.util.ArrayList<>(dynamicBodies.getAll());
        for (engine.helios.physics.dynamic.DynamicBody body : dynList) {
            blockCache.expandWindow(
                    body.getPosition().getX(),
                    body.getPosition().getY(),
                    body.getPosition().getZ());
        }
        dynamicBodies.step(blockCache);

        // Broad phase: emit entity-vs-dynamic candidate pairs
        candidatePairs.clear();
        broadPhase.buildEntities(entityBodies);
        broadPhase.buildDynamic(dynList);
        broadPhase.queryEntityVsDynamic(entityBodies, dynList, candidatePairs);
        // Narrow phase: discrete AABB push-out + impulse exchange for entity-vs-dynamic
        for (long[] pair : candidatePairs.pairs()) {
            int ei = (int) pair[0];
            int di = (int) pair[1];
            if (ei >= entityBodies.size() || di >= dynList.size()) continue;
            resolveEntityDynamicContact(entityBodies.get(ei), dynList.get(di));
        }

        // ── Phase 5: Creation solver — world collision ──────────────────────
        for (PhysicsCreation creation : creations) {
            creation.step(blockCache);
            CreationSolver.solve(creation, blockCache);
        }

        // ── Phase 6: Position correction (stub — Phase F) ────────────────────
        /* Baumgarte stabilisation for residual penetration. */

        // ── Phase 7: Sync out ────────────────────────────────────────────────
        for (EntityBody body : entityBodies) {
            body.syncOut();
        }
    }

    /**
     * Resolves a discrete AABB overlap between an entity and a dynamic body
     * using a mass-weighted impulse, per the cross-system interaction matrix
     * (discrete push-out, no bounce).
     *
     * <p><b>Positional correction</b> separates the pair along the axis of
     * least penetration, split by reciprocal mass so the heavier object barely
     * moves. The entity is very heavy relative to a prop, so a light body is
     * pushed almost entirely off it while the entity holds its ground; a heavy
     * body, however, can still shove the entity. The entity's own downward
     * correction is suppressed while it is grounded — the floor's normal force
     * supports it, so a body resting on its head must not drive it into the
     * ground. The dynamic body's correction is swept against world geometry so
     * it is never pushed into solid blocks.
     *
     * <p><b>Velocity impulse</b> removes the approaching component of relative
     * velocity along the contact normal with zero restitution, distributed by
     * reciprocal mass. A moving entity therefore kicks a light prop forward
     * while barely slowing, and a heavy prop can transfer real momentum into
     * the entity.
     *
     * <p>Held bodies are skipped — their own collision pass in
     * {@link engine.helios.physics.dynamic.DynamicBody#step} already resolves
     * world contact while the manipulator drives them.
     *
     * @param eb the entity body.
     * @param db the dynamic body.
     */
    private void resolveEntityDynamicContact(EntityBody eb,
                                             engine.helios.physics.dynamic.DynamicBody db) {
        if (db.isHeld()) return;

        double eMinX = eb.getPosX() - eb.getHalfW(), eMaxX = eb.getPosX() + eb.getHalfW();
        double eMinY = eb.getPosY(),                  eMaxY = eb.getPosY() + eb.getHeight();
        double eMinZ = eb.getPosZ() - eb.getHalfD(),  eMaxZ = eb.getPosZ() + eb.getHalfD();

        engine.strata.core.util.math.AABB dAabb = db.getWorldAABB();
        double dMinX = dAabb.getMin().getX(), dMaxX = dAabb.getMax().getX();
        double dMinY = dAabb.getMin().getY(), dMaxY = dAabb.getMax().getY();
        double dMinZ = dAabb.getMin().getZ(), dMaxZ = dAabb.getMax().getZ();

        double overlapX = Math.min(eMaxX, dMaxX) - Math.max(eMinX, dMinX);
        double overlapY = Math.min(eMaxY, dMaxY) - Math.max(eMinY, dMinY);
        double overlapZ = Math.min(eMaxZ, dMaxZ) - Math.max(eMinZ, dMinZ);
        if (overlapX <= 0.0 || overlapY <= 0.0 || overlapZ <= 0.0) return;

        // ── Contact normal: unit axis of least penetration, entity → body ────
        double ecx = eb.getPosX(), ecy = eb.getPosY() + eb.getHeight() * 0.5, ecz = eb.getPosZ();
        double dcx = (dMinX + dMaxX) * 0.5, dcy = (dMinY + dMaxY) * 0.5, dcz = (dMinZ + dMaxZ) * 0.5;

        double nx = 0.0, ny = 0.0, nz = 0.0, penetration;
        if (overlapX <= overlapY && overlapX <= overlapZ) {
            nx = (dcx >= ecx ? 1.0 : -1.0); penetration = overlapX;
        } else if (overlapY <= overlapX && overlapY <= overlapZ) {
            ny = (dcy >= ecy ? 1.0 : -1.0); penetration = overlapY;
        } else {
            nz = (dcz >= ecz ? 1.0 : -1.0); penetration = overlapZ;
        }

        // ── Mass-weighted split ──────────────────────────────────────────────
        double eInv = eb.getInvMass();
        double dInv = db.getInvMass();
        double totalInv = eInv + dInv;
        if (totalInv <= 0.0) return;
        double entityShare  = eInv / totalInv;
        double dynamicShare = dInv / totalInv;

        // ── Positional correction ────────────────────────────────────────────
        double eNudgeY = -ny * penetration * entityShare;
        if (eb.isOnGround() && eNudgeY < 0.0) {
            eNudgeY = 0.0; // ground supports the entity; do not sink it
        }
        eb.nudge(-nx * penetration * entityShare, eNudgeY, -nz * penetration * entityShare);

        db.pushOut(nx * penetration * dynamicShare,
                    ny * penetration * dynamicShare,
                    nz * penetration * dynamicShare,
                    blockCache);

        // ── Velocity impulse (no restitution) ────────────────────────────────
        double vRelN = (db.getVelX() - eb.getVelX()) * nx
                     + (db.getVelY() - eb.getVelY()) * ny
                     + (db.getVelZ() - eb.getVelZ()) * nz;
        if (vRelN < 0.0) {
            double j = -vRelN / totalInv;
            db.applyImpulse(nx * j * dInv, ny * j * dInv, nz * j * dInv);
            eb.applyImpulse(-nx * j * eInv, -ny * j * eInv, -nz * j * eInv);
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Block invalidation
    // ═══════════════════════════════════════════════════════════════════════

    /** Invalidates a single block in the shape cache and wakes nearby dynamic bodies. */
    public void invalidateBlock(engine.strata.core.util.BlockPos pos) {
        blockCache.invalidateAt(pos);
        dynamicBodies.wakeNear(pos.getX(), pos.getY(), pos.getZ());
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Teardown & debug
    // ═══════════════════════════════════════════════════════════════════════

    public void shutdown() {
        executor.shutdown();
        entityBodies.clear();
        dynamicBodies.clear();
        creations.clear();
        blockCache.clear();
        LOG.info("[PhysicsWorld] - Shutdown - Physics world released");
    }

    public String getDebugInfo() {
        return String.format("Physics: %d entities, %d dynamic, %d creations, %d blocks",
                entityBodies.size(), dynamicBodies.size(),
                creations.size(), blockCache.cacheSize());
    }

    public BlockShapeCache getBlockCache() {
        return blockCache;
    }

    /** @return unmodifiable view of all active entity bodies — used by the debug renderer. */
    public java.util.List<engine.helios.physics.entity.EntityBody> getEntityBodies() {
        return java.util.Collections.unmodifiableList(entityBodies);
    }

    public DynamicBodyManager getDynamicBodies() {
        return dynamicBodies;
    }

    public PlayerManipulator getManipulator() {
        return manipulator;
    }
}
