package engine.helios.physics.jolt;

import com.github.stephengold.joltjni.BodyInterface;
import com.github.stephengold.joltjni.BroadPhaseLayerInterfaceTable;
import com.github.stephengold.joltjni.JobSystem;
import com.github.stephengold.joltjni.JobSystemThreadPool;
import com.github.stephengold.joltjni.Jolt;
import com.github.stephengold.joltjni.ObjectLayerPairFilterTable;
import com.github.stephengold.joltjni.ObjectVsBroadPhaseLayerFilterTable;
import com.github.stephengold.joltjni.PhysicsSettings;
import com.github.stephengold.joltjni.PhysicsSystem;
import com.github.stephengold.joltjni.TempAllocator;
import com.github.stephengold.joltjni.TempAllocatorImpl;
import com.github.stephengold.joltjni.Vec3;
import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

// ===============================================================
// PhysicsWorld
// ===============================================================

/**
 * The Jolt simulation for a single {@code World}: the {@link PhysicsSystem} plus
 * the scratch allocator, job system, and layer-filter tables it depends on.
 *
 * <p>Construction runs the per-world half of Jolt setup (the process-wide half
 * lives in {@link JoltBootstrap}): it allocates a temp allocator and a
 * thread-pool job system, builds the two-layer collision scheme described in
 * {@link PhysicsLayers}, and initialises the physics system with sensible
 * capacity limits and downward gravity.
 *
 * <p>Stepping is deliberately fixed-rate. {@link #step()} always advances the
 * simulation by exactly {@link #FIXED_TIME_STEP} seconds, decoupling physics
 * from render framerate; callers invoke it once per logic tick. This is the key
 * correctness fix over the previous hand-rolled integrator, which scaled motion
 * by the render interpolation fraction and so ran faster or slower with
 * framerate.
 *
 * <p>The world owns native resources and must be shut down. {@link #shutdown()}
 * releases them in the reverse of their construction order, as Jolt's stack-based
 * temp allocator requires.
 */
public final class PhysicsWorld {

    private static final Logger LOG = CoreLogger.get(PhysicsWorld.class);

    // ═══════════════════════════════════════════════════════════════════════
    // Tuning
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * The fixed simulation step, matching the engine's 40&nbsp;TPS logic tick
     * ({@code 1 / 40 = 0.025} seconds). Physics advances by exactly this much on
     * every {@link #step()} regardless of render framerate.
     */
    public static final float FIXED_TIME_STEP = 1.0f / 40.0f;

    /** Downward gravity in blocks (metres) per second squared. */
    private static final float GRAVITY = -24.0f;

    /**
     * The number of Jolt collision sub-steps per {@link #step()}. One is stable
     * at this tick rate; raising it improves stacking accuracy at higher cost.
     */
    private static final int COLLISION_STEPS = 1;

    /** Scratch memory for a single simulation step; 32&nbsp;MB suits thousands of bodies. */
    private static final int TEMP_ALLOCATOR_BYTES = 32 * 1024 * 1024;

    // Capacity limits. Generous for a voxel world streaming many static bodies.
    private static final int MAX_BODIES = 65_536;
    private static final int NUM_BODY_MUTEXES = 0; // 0 = Jolt default
    private static final int MAX_BODY_PAIRS = 65_536;
    private static final int MAX_CONTACT_CONSTRAINTS = 20_480;

    // ═══════════════════════════════════════════════════════════════════════
    // Native resources
    // ═══════════════════════════════════════════════════════════════════════

    private final TempAllocator tempAllocator;
    private final JobSystem jobSystem;
    private final PhysicsSystem physicsSystem;
    private final BodyInterface bodyInterface;

    /*
     * The layer-filter tables are referenced by the physics system by pointer,
     * so they must stay reachable for the system's whole lifetime. They are held
     * here purely to keep them alive; nothing reads them after init.
     */
    private final BroadPhaseLayerInterfaceTable broadPhaseLayers;
    private final ObjectVsBroadPhaseLayerFilterTable objectVsBroadPhaseFilter;
    private final ObjectLayerPairFilterTable objectLayerPairFilter;

    /**
     * Applies per-block friction and restitution to dynamic bodies contacting
     * terrain. Held for its whole lifetime because the physics system references
     * it by pointer once registered.
     */
    private final TerrainContactListener contactListener;

    private boolean active = true;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Builds the physics world, initialising the global Jolt runtime on first
     * use and then the per-world system, allocators, and collision layers.
     *
     * @throws PhysicsInitException if Jolt cannot be initialised.
     */
    public PhysicsWorld() {
        JoltBootstrap.ensureInitialized();

        this.tempAllocator = new TempAllocatorImpl(TEMP_ALLOCATOR_BYTES);

        int workerThreads = Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
        this.jobSystem = new JobSystemThreadPool(
                Jolt.cMaxPhysicsJobs, Jolt.cMaxPhysicsBarriers, workerThreads);

        // Broad-phase layer interface: map each object layer to a broad-phase layer.
        this.broadPhaseLayers = new BroadPhaseLayerInterfaceTable(
                PhysicsLayers.OBJECT_LAYER_COUNT, PhysicsLayers.BROAD_PHASE_LAYER_COUNT);
        broadPhaseLayers.mapObjectToBroadPhaseLayer(
                PhysicsLayers.OBJECT_STATIC, PhysicsLayers.BROAD_PHASE_STATIC);
        broadPhaseLayers.mapObjectToBroadPhaseLayer(
                PhysicsLayers.OBJECT_MOVING, PhysicsLayers.BROAD_PHASE_MOVING);

        // Object-vs-object filter: static never collides with static.
        this.objectLayerPairFilter =
                new ObjectLayerPairFilterTable(PhysicsLayers.OBJECT_LAYER_COUNT);
        objectLayerPairFilter.enableCollision(
                PhysicsLayers.OBJECT_MOVING, PhysicsLayers.OBJECT_STATIC);
        objectLayerPairFilter.enableCollision(
                PhysicsLayers.OBJECT_MOVING, PhysicsLayers.OBJECT_MOVING);
        objectLayerPairFilter.disableCollision(
                PhysicsLayers.OBJECT_STATIC, PhysicsLayers.OBJECT_STATIC);

        // Object-vs-broad-phase filter derived from the two tables above.
        this.objectVsBroadPhaseFilter = new ObjectVsBroadPhaseLayerFilterTable(
                broadPhaseLayers, PhysicsLayers.BROAD_PHASE_LAYER_COUNT,
                objectLayerPairFilter, PhysicsLayers.OBJECT_LAYER_COUNT);

        this.physicsSystem = new PhysicsSystem();
        physicsSystem.init(
                MAX_BODIES, NUM_BODY_MUTEXES, MAX_BODY_PAIRS, MAX_CONTACT_CONSTRAINTS,
                broadPhaseLayers, objectVsBroadPhaseFilter, objectLayerPairFilter);
        physicsSystem.setGravity(new Vec3(0.0f, GRAVITY, 0.0f));

        // Let bodies sleep so idle terrain and resting entities cost nothing.
        PhysicsSettings settings = physicsSystem.getPhysicsSettings();
        settings.setAllowSleeping(true);
        physicsSystem.setPhysicsSettings(settings);

        this.bodyInterface = physicsSystem.getBodyInterface();

        /*
         * Register the terrain contact listener so dynamic bodies pick up the
         * friction and restitution of the block they touch. Characters are
         * unaffected (they don't report through this listener), so this is inert
         * until dynamic rigid bodies are added to the world.
         */
        this.contactListener = new TerrainContactListener();
        physicsSystem.setContactListener(contactListener);

        LOG.info("[PhysicsWorld] - Init - Physics world created ({} worker threads, {} max bodies)",
                workerThreads, MAX_BODIES);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Simulation
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Advances the simulation by exactly one {@link #FIXED_TIME_STEP}. Call once
     * per logic tick, after entity controllers have set their desired
     * velocities and before positions are read back for rendering.
     *
     * @throws IllegalStateException if the world has been shut down.
     */
    public void step() {
        requireActive();
        physicsSystem.update(FIXED_TIME_STEP, COLLISION_STEPS, tempAllocator, jobSystem);
    }

    /**
     * Rebuilds the broad-phase tree. Worth calling once after a large batch of
     * static bodies is streamed in, since adding many bodies one at a time
     * leaves the tree unbalanced until the next rebuild.
     */
    public void optimizeBroadPhase() {
        requireActive();
        physicsSystem.optimizeBroadPhase();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Access
    // ═══════════════════════════════════════════════════════════════════════

    /** @return the locking body interface used to create, add, and move bodies. */
    public BodyInterface bodyInterface() {
        requireActive();
        return bodyInterface;
    }

    /** @return the underlying Jolt physics system. */
    public PhysicsSystem system() {
        requireActive();
        return physicsSystem;
    }

    /** @return the scratch allocator, required by character extended-update calls. */
    public TempAllocator tempAllocator() {
        requireActive();
        return tempAllocator;
    }

    /** @return the current gravity vector. */
    public Vec3 gravity() {
        requireActive();
        return physicsSystem.getGravity();
    }

    /**
     * @return the terrain contact listener, used to register a body's surface
     *         material so dynamic bodies get per-block friction and restitution.
     */
    public TerrainContactListener contactListener() {
        requireActive();
        return contactListener;
    }

    /** @return the number of bodies currently in the simulation. */
    public int bodyCount() {
        requireActive();
        return physicsSystem.getNumBodies();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Teardown
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Releases the world's native resources. After this the world is inert and
     * any further use throws. The global Jolt runtime from {@link JoltBootstrap}
     * is intentionally left initialised so another world can be created.
     */
    public void shutdown() {
        if (!active) {
            return;
        }
        active = false;

        /*
         * Release in reverse construction order. The physics system references
         * the layer tables, so it must close first; the temp allocator asserts
         * that all its allocations are freed, so it closes last.
         */
        physicsSystem.close();
        objectVsBroadPhaseFilter.close();
        objectLayerPairFilter.close();
        broadPhaseLayers.close();
        contactListener.clear();
        contactListener.close();
        jobSystem.close();
        tempAllocator.close();

        LOG.info("[PhysicsWorld] - Shutdown - Physics world released");
    }

    /** @return {@code true} while the world is usable (not shut down). */
    public boolean isActive() {
        return active;
    }

    private void requireActive() {
        if (!active) {
            throw new IllegalStateException(
                    "[PhysicsWorld] - Error - Operation on a physics world that has been shut down");
        }
    }
}
