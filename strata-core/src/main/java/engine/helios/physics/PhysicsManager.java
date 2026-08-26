package engine.helios.physics;

import engine.helios.physics.core.PhysicsWorld;
import engine.helios.physics.creation.PhysicsCreation;
import engine.helios.physics.dynamic.DynamicBody;
import engine.helios.physics.dynamic.DynamicBodyManager;
import engine.helios.physics.dynamic.PlayerManipulator;
import engine.helios.physics.entity.EntityBody;
import engine.strata.common.item.ItemStack;
import java.util.List;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.World;
import org.apache.logging.log4j.Logger;

// ===============================================================
// PhysicsManager
// ===============================================================

/**
 * The per-{@link World} physics orchestrator — the single public entry point
 * the game layer uses to interact with the custom physics engine.
 *
 * <p>PhysicsManager owns the {@link PhysicsWorld} and acts as the bridge
 * between the game-layer entity model ({@link RigidBody}) and the internal
 * physics state ({@code EntityBody}, {@code DynamicBody}, etc.).
 * It is constructed by {@link World} and kept alive for the world's lifetime.
 *
 * <p><b>Integration with {@code engine.strata.core.world}:</b>
 * <ul>
 *   <li>Constructed with a {@link World} reference; block data, chunk loading
 *       state, and block IDs are read from it directly on the tick thread.</li>
 *   <li>{@link World#setBlock} calls {@link #onBlockChanged} so the block
 *       shape cache is invalidated synchronously with every edit.</li>
 *   <li>Entity positions set by {@link World} entity management call
 *       {@link #registerRigidBody} / {@link #unregisterRigidBody}.</li>
 * </ul>
 *
 * <p><b>Current implementation: Phases B–D.</b>
 * Entity rigid bodies (living entities driven by a {@link RigidBody}) are
 * fully simulated: swept-AABB collision against all block shapes, step-up,
 * surface friction, and gravity. Dynamic objects (System 3), physics creations
 * (System 4), and the parallel threading layer (Phase E) are stubs to be
 * filled in subsequent phases.
 */
public final class PhysicsManager {

    private static final Logger LOG = CoreLogger.get(PhysicsManager.class);

    private final PhysicsWorld physicsWorld;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    public PhysicsManager(World world) {
        this.physicsWorld = new PhysicsWorld(world);
        LOG.info("Custom physics manager ready");
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Simulation
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Advances the physics simulation by one fixed tick.
     * Called from {@link World#tick()} once per game tick.
     */
    public void tick() {
        physicsWorld.step();
    }

    /**
     * Advances one registered entity, and nothing else, by one fixed tick.
     *
     * <p>The client's path: it predicts the player whose input it holds and is told
     * where everything else is. See {@link PhysicsWorld#stepBody} for why stepping the
     * rest on a mirror is not merely wasted work but an active disagreement.
     *
     * @param entity the entity to step.
     * @return {@code true} if it had a body to step.
     */
    public boolean tickBody(RigidBody entity) {
        EntityBody body = physicsWorld.bodyOf(entity);
        if (body == null) {
            return false;
        }
        physicsWorld.stepBody(body);
        return true;
    }

    /**
     * Drops cached block shapes outside the last window set.
     *
     * <p>For a caller that steps bodies one at a time with {@link #tickBody}: run it
     * once per tick, not once per step. {@link #tick()} does its own.
     */
    public void trimBlockCache() {
        physicsWorld.trimBlockCache();
    }

    /**
     * Finds the physics body driving an entity, for a caller that needs to read or
     * overwrite its state directly — reconciliation, which compares against the
     * body's velocity and snaps it.
     *
     * @param entity the entity bridge to look up.
     * @return its body, or {@code null} if it was never registered.
     */
    public EntityBody bodyOf(RigidBody entity) {
        return physicsWorld.bodyOf(entity);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Entity registration
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Registers an entity with the simulation. An {@code EntityBody} is created
     * from the entity's current position and collision box dimensions and added
     * to the active body set.
     *
     * @param entity the entity to register; no-op if {@code null}.
     */
    public void registerRigidBody(RigidBody entity) {
        if (entity == null) {
            return;
        }
        physicsWorld.addEntity(entity);
        LOG.debug("Entity body added");
    }

    /**
     * Removes an entity from the simulation and destroys its {@code EntityBody}.
     *
     * @param entity the entity to remove; no-op if {@code null}.
     */
    public void unregisterRigidBody(RigidBody entity) {
        if (entity == null) {
            return;
        }
        physicsWorld.removeEntity(entity);
        LOG.debug("Entity body removed");
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Block invalidation
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Invalidates the block shape cache entry for the edited position so the
     * next physics query re-resolves from the world. Called synchronously from
     * {@link World#setBlock} before the tick resumes.
     *
     * @param pos the edited block position.
     */
    public void onBlockChanged(BlockPos pos) {
        physicsWorld.invalidateBlock(pos);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Dynamic bodies (System 3)
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Spawns a dynamic body carrying an {@link ItemStack} at the given world
     * position. The body falls, bounces, and slides according to the block it
     * rests on. Returns the UUID of the new body for later despawn.
     *
     * @param stack   the item stack this body represents.
     * @param x       world X of the spawn point.
     * @param y       world Y of the spawn point.
     * @param z       world Z of the spawn point.
     * @return the new physics body.
     */
    public DynamicBody dropItem(ItemStack stack, double x, double y, double z) {
        return physicsWorld.getDynamicBodies().spawnItem(stack, x, y, z);
    }

    /**
     * Despawns the dynamic body with the given id (e.g. when a dropped item is
     * picked up or a prop is destroyed).
     *
     * @param id the body's UUID.
     * @return {@code true} if the body existed and was removed.
     */
    public boolean despawnBody(java.util.UUID id) {
        return physicsWorld.getDynamicBodies().despawn(id);
    }

    /** @return the dynamic body manager for direct access. */
    public DynamicBodyManager getDynamicBodies() {
        return physicsWorld.getDynamicBodies();
    }

    /** @return the player manipulation system (grab / hold / throw). */
    public PlayerManipulator getManipulator() {
        return physicsWorld.getManipulator();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Physics Creations (System 4)
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Registers a {@link PhysicsCreation} (player-built vehicle or structure)
     * with the simulation. The creation receives gravity, force applicator
     * impulses, and full world collision from this tick onwards.
     *
     * @param creation the creation to register.
     */
    public void addCreation(PhysicsCreation creation) {
        physicsWorld.addCreation(creation);
    }

    /** Removes a creation from the simulation. */
    public void removeCreation(PhysicsCreation creation) {
        physicsWorld.removeCreation(creation);
    }

    /** @return an unmodifiable view of all live creations. */
    public List<PhysicsCreation> getCreations() {
        return physicsWorld.getCreations();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Teardown & debug
    // ═══════════════════════════════════════════════════════════════════════

    /** Releases all physics resources. Called when the world is unloaded. */
    public void shutdown() {
        physicsWorld.shutdown();
        LOG.info("Physics manager released");
    }

    /** @return all active entity physics bodies — used by the debug renderer. */
    public List<EntityBody> getEntityBodies() {
        return physicsWorld.getEntityBodies();
    }

    /** @return a single-line debug summary for the HUD. */
    public String getDebugInfo() {
        return physicsWorld.getDebugInfo();
    }

    /** @return the underlying physics world, for advanced callers. */
    public PhysicsWorld getPhysicsWorld() {
        return physicsWorld;
    }
}
