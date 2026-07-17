package engine.helios.physics;

import engine.helios.physics.jolt.ChunkCollisionManager;
import engine.helios.physics.jolt.CharacterController;
import engine.helios.physics.jolt.PhysicsMaterialType;
import engine.helios.physics.jolt.PhysicsWorld;
import engine.strata.core.registries.BlockRegistry;
import engine.strata.core.util.BlockPos;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.util.Vec3d;
import engine.strata.core.world.World;
import engine.strata.core.world.block.Block;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

// ===============================================================
// PhysicsManager
// ===============================================================

/**
 * The per-{@code World} physics orchestrator: it owns the {@link PhysicsWorld}
 * and its {@link ChunkCollisionManager}, gives every registered {@link RigidBody} a
 * {@link CharacterController}, and drives one fixed simulation step per tick.
 *
 * <p>The old manager did all the work itself &mdash; gravity, swept-AABB
 * collision, entity-vs-entity resolution &mdash; in Java, on the tick thread, and
 * scaled everything by the render interpolation fraction, which is why it felt
 * laggy. This manager delegates all of that to Jolt and does only orchestration:
 * decide which blocks need collision bodies, feed each entity's movement intent
 * into its character, step the simulation once at a fixed timestep, and copy the
 * resolved positions back onto the entities.
 *
 * <p>Block collision is streamed. Each tick the manager unions a cubic window
 * around every registered body into a set of active regions and hands it to the
 * block-body factory, which materialises static bodies for solid blocks in those
 * regions and releases the rest &mdash; so the physics world only ever holds
 * collision geometry near the things that can collide with it.
 */
public final class PhysicsManager {

    private static final Logger LOG = CoreLogger.get(PhysicsManager.class);

    /**
     * Horizontal collision window radius in blocks. Sections within this
     * distance in X and Z are kept resident. One full section of padding beyond
     * the player's current section ensures wall collision is always available.
     */
    private static final int H_WINDOW_BLOCKS = ChunkCollisionManager.SECTION_SIZE;

    /**
     * Vertical collision window radius in blocks. Kept smaller than the
     * horizontal window so the player moving to extreme Y (open sky, deep
     * underground) does not stream dozens of empty sections. Two sections in Y
     * is enough: the one the player occupies and one above or below it.
     */
    /*
     * Vertical collision window. A full section (not half) so that building
     * straight up keeps the section you're standing on — and the one above —
     * resident, instead of the edit falling into pendingEdits and the collision
     * body only appearing after you move back into range.
     */
    private static final int V_WINDOW_BLOCKS = ChunkCollisionManager.SECTION_SIZE;

    private final World world;
    private final PhysicsWorld physics;
    private final ChunkCollisionManager blockBodies;

    private final List<RigidBody> bodies = new ArrayList<>();

    // Per-tick statistics.
    private int activeBodies = 0;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Creates the physics world and block-body streamer for a world.
     *
     * @param world the world to simulate.
     */
    public PhysicsManager(World world) {
        this.world = world;
        this.physics = new PhysicsWorld();
        this.blockBodies = new ChunkCollisionManager(world, physics);
        LOG.info("[PhysicsManager] - Init - Jolt physics manager ready");
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Registration
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Registers a body with the simulation, building its capsule character from
     * the body's collision box and spawning it at the body's current position.
     * Idempotent for a body already registered.
     *
     * @param body the rigid body to simulate.
     */
    public void registerRigidBody(RigidBody body) {
        if (body == null || body.hasController()) {
            return;
        }

        float width = body.getWidth();
        float height = body.getHeight();
        float radius = Math.max(0.1f, width * 0.5f);
        // The capsule needs height > 2 * radius; clamp defensively.
        float safeHeight = Math.max(height, 2.0f * radius + 0.1f);

        Vec3d pos = body.getPosition();
        CharacterController controller = new CharacterController(
                physics, radius, safeHeight, pos.getX(), pos.getY(), pos.getZ());

        body.attachController(controller);
        bodies.add(body);
        LOG.debug("[PhysicsManager] - Register - Body registered ({} total)", bodies.size());
    }

    /**
     * Removes a body from the simulation and destroys its character.
     *
     * @param body the body to remove.
     */
    public void unregisterRigidBody(RigidBody body) {
        if (body == null) {
            return;
        }
        CharacterController controller = body.getController();
        if (controller != null) {
            controller.destroy();
            body.attachController(null);
        }
        bodies.remove(body);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Simulation
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Advances physics by one fixed tick: stream block bodies around the entities,
     * push each entity's movement intent into its character, step Jolt once, then
     * read resolved positions back onto the entities.
     */
    public void tick() {
        activeBodies = 0;

        // 1. Stream the static block bodies that surround the entities.
        streamBlockBodies();

        // 2. Push movement intent into each character.
        for (RigidBody body : bodies) {
            CharacterController controller = body.getController();
            if (controller == null) {
                continue;
            }
            activeBodies++;

            if (body.isNoClip()) {
                /*
                 * Noclip / free-fly: bypass collision entirely by teleporting the
                 * character to the position the entity computed itself. Keeps
                 * debug fly-through working without leaving the physics world.
                 */
                Vec3d p = body.getPosition();
                controller.teleport(p.getX(), p.getY(), p.getZ());
                continue;
            }

            PhysicsMaterialType groundMaterial = resolveGroundMaterial(body);
            boolean jump = body.consumeJumpRequest();
            float jumpSpeed = body.getJumpSpeed();

            Vec3d v = body.getVelocity();
            controller.move(v.getX(), v.getZ(), jump, jumpSpeed, groundMaterial);
        }

        // 3. Step the simulation once at the fixed timestep.
        physics.step();

        // 4. Read resolved positions back onto the entities.
        for (RigidBody body : bodies) {
            if (body.isNoClip()) {
                // Position is authoritative on the entity in noclip; don't overwrite.
                continue;
            }
            body.syncFromController();
        }
    }

    /**
     * Unions a collision window around every registered body and reconciles the
     * resident block bodies with that set.
     */
    private void streamBlockBodies() {
        Set<ChunkCollisionManager.SectionKey> active = new HashSet<>();
        for (RigidBody body : bodies) {
            if (!body.hasController()) {
                continue;
            }
            Vec3d p = body.getPosition();
            active.addAll(ChunkCollisionManager.sectionsAround(
                    p.getX(), p.getY(), p.getZ(), H_WINDOW_BLOCKS, V_WINDOW_BLOCKS));
        }
        blockBodies.sync(active);
    }

    /**
     * Resolves the physics material of the block directly beneath a body's feet,
     * used to make ice, honey, and bouncy blocks feel different underfoot.
     *
     * @param body the body to sample under.
     * @return the supporting block's material, or {@code null} if the block below
     *         is air or unknown.
     */
    private PhysicsMaterialType resolveGroundMaterial(RigidBody body) {
        Vec3d p = body.getPosition();
        BlockPos below = new BlockPos(p.getX(), p.getY() - 0.1, p.getZ());
        short blockId = world.getBlockId(below);
        if (blockId == 0) {
            return null;
        }
        Block block = BlockRegistry.getByNumericId(blockId);
        return block != null ? block.getPhysicsMaterial() : null;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Block edits
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Notifies the streamer that a block changed so the surrounding collision
     * bodies are rebuilt. Call after a place or break.
     *
     * @param pos the edited block position.
     */
    public void onBlockChanged(BlockPos pos) {
        blockBodies.invalidateAt(pos);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Teardown & stats
    // ═══════════════════════════════════════════════════════════════════════

    /** Destroys all characters and block bodies but keeps the physics world. */
    public void clear() {
        for (RigidBody body : bodies) {
            CharacterController controller = body.getController();
            if (controller != null) {
                controller.destroy();
                body.attachController(null);
            }
        }
        bodies.clear();
        blockBodies.clear();
        LOG.info("[PhysicsManager] - Clear - All bodies cleared");
    }

    /** Fully releases the physics world. The manager is inert afterwards. */
    public void shutdown() {
        for (RigidBody body : bodies) {
            CharacterController controller = body.getController();
            if (controller != null) {
                controller.destroy();
                body.attachController(null);
            }
        }
        bodies.clear();
        blockBodies.shutdown();
        physics.shutdown();
        LOG.info("[PhysicsManager] - Shutdown - Physics manager released");
    }

    /** @return debug summary of the physics state. */
    public String getDebugInfo() {
        return String.format("Physics: %d bodies active, %d block regions, %d jolt bodies",
                activeBodies, blockBodies.residentSectionCount(), physics.bodyCount());
    }

    /** @return the number of bodies stepped this tick. */
    public int getActivePhysicsCount() {
        return activeBodies;
    }

    /** @return the underlying physics world, for advanced callers. */
    public PhysicsWorld getPhysicsWorld() {
        return physics;
    }

    /** @return the chunk collision manager, for debug geometry collection. */
    public ChunkCollisionManager getChunkCollisionManager() {
        return blockBodies;
    }
}
