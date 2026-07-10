package engine.helios.physics.jolt;

import com.github.stephengold.joltjni.BodyCreationSettings;
import com.github.stephengold.joltjni.BodyInterface;
import com.github.stephengold.joltjni.Quat;
import com.github.stephengold.joltjni.RVec3;
import com.github.stephengold.joltjni.ShapeRefC;
import com.github.stephengold.joltjni.enumerate.EActivation;
import com.github.stephengold.joltjni.enumerate.EMotionType;
import engine.strata.core.registries.BlockRegistry;
import engine.strata.core.util.BlockPos;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.World;
import engine.strata.core.world.block.Block;
import engine.strata.core.world.chunk.SubChunk;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

// ===============================================================
// ChunkCollisionManager
// ===============================================================

/**
 * Streams the world's terrain into Jolt as one merged compound body per chunk
 * section, rebuilding a section's shape on a background thread whenever its
 * blocks change &mdash; the collision analogue of the render chunk mesher.
 *
 * <p>This replaces the earlier one-body-per-block streamer. A section is a
 * {@link SubChunk#SIZE}-cubed cube of blocks (matching the render mesher's unit);
 * its collision geometry is a single static body whose shape is a
 * {@link ChunkCollisionShape} &mdash; a compound of greedy-merged boxes. Collapsing
 * thousands of unit-cube bodies into one compound per section slashes broad-phase
 * cost and body count, and makes a whole section's collision appear or vanish in
 * one operation.
 *
 * <p><strong>Streaming.</strong> Each tick the manager is told which sections are
 * active (near an entity). Newly active sections whose terrain has finished
 * generating are queued for baking; sections that leave the window have their
 * body destroyed. Only sections near things that can collide ever hold geometry.
 *
 * <p><strong>Background rebuild.</strong> Baking a section &mdash; reading its
 * blocks, greedy-merging, and building the native compound &mdash; runs on a
 * worker pool, never the tick thread. When a bake finishes it is placed on a
 * completion queue; the next {@link #tick()} drains that queue and installs each
 * shape with a single {@code setShape} (for an existing body) or a body create
 * (for a new section). Edits to a section coalesce: repeated edits in one tick
 * enqueue the section once, and a rebuild already in flight is superseded by
 * re-marking the section dirty.
 *
 * <p><strong>Materials.</strong> Boxes are merged per material, so each sub-shape
 * is single-material. The baked shape's sub-shape&rarr;material map is registered
 * with the {@link TerrainContactListener} so a dynamic body gets the exact
 * friction of the box it lands on.
 */
public final class ChunkCollisionManager {

    private static final Logger LOG = CoreLogger.get(ChunkCollisionManager.class);

    /** Edge length of a collision section in blocks; matches the render mesher. */
    public static final int SECTION_SIZE = SubChunk.SIZE;

    /**
     * Maximum number of sections whose blocks are sampled (on the tick thread)
     * per call to {@link #sync(Set)}. Sampling a section reads
     * {@code SECTION_SIZE³} blocks from the world; capping this prevents a
     * large burst of new sections from blocking the tick thread for multiple
     * milliseconds in a single frame. Remaining dirty sections are processed
     * on subsequent ticks.
     */
    private static final int MAX_BAKES_PER_TICK = 4;

    private final World world;
    private final PhysicsWorld physics;

    /** Sections that currently have a body in the simulation. */
    private final Map<SectionKey, Section> sections = new HashMap<>();

    /** Sections queued for (re)bake but not yet handed to a worker. */
    private final Set<SectionKey> dirty = new HashSet<>();

    /** Finished bakes waiting to be installed on the tick thread. */
    private final ConcurrentLinkedQueue<BakeResult> completed = new ConcurrentLinkedQueue<>();

    /** Sections a worker is currently baking, so we don't double-submit. */
    private final Set<SectionKey> inFlight = ConcurrentHashMap.newKeySet();

    private final ThreadPoolExecutor bakeExecutor;

    private int builtThisTick = 0;
    private int removedThisTick = 0;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * @param world   the world whose terrain is streamed into physics.
     * @param physics the physics world that owns the body interface and listener.
     */
    public ChunkCollisionManager(World world, PhysicsWorld physics) {
        this.world = world;
        this.physics = physics;

        int workers = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
        this.bakeExecutor = new ThreadPoolExecutor(
                workers, workers, 30L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), new CollisionBakeThreadFactory());
        bakeExecutor.allowCoreThreadTimeOut(true);

        LOG.info("[ChunkCollision] - Init - Chunk collision manager ready ({} bake workers)", workers);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Streaming
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Reconciles resident section bodies with the requested active set, installs
     * any finished bakes, and queues newly active sections for baking.
     *
     * @param activeSections the sections that should currently hold collision
     *                       geometry (near an entity).
     */
    public void sync(Set<SectionKey> activeSections) {
        builtThisTick = 0;
        removedThisTick = 0;

        // 1. Install finished bakes first so freshly loaded terrain collides ASAP.
        installCompleted(activeSections);

        // 2. Drop sections that have left the active window.
        List<SectionKey> toRemove = new ArrayList<>();
        for (SectionKey key : sections.keySet()) {
            if (!activeSections.contains(key)) {
                toRemove.add(key);
            }
        }
        for (SectionKey key : toRemove) {
            removeSection(key);
        }

        // 3. Queue newly active, generated sections for baking.
        for (SectionKey key : activeSections) {
            boolean resident = sections.containsKey(key);
            if (!resident && !inFlight.contains(key) && isSectionColumnLoaded(key)) {
                dirty.add(key);
            }
        }

        // 4. Submit dirty sections to the bake pool.
        submitDirty(activeSections);

        if (builtThisTick > 0 || removedThisTick > 0) {
            LOG.debug("[ChunkCollision] - Sync - +{} sections, -{} sections ({} resident, {} in flight)",
                    builtThisTick, removedThisTick, sections.size(), inFlight.size());
        }
    }

    /**
     * Computes sections overlapping a cubic window of the given block radius.
     *
     * @param centerX      window centre world X.
     * @param centerY      window centre world Y.
     * @param centerZ      window centre world Z.
     * @param radiusBlocks half-extent of the window in all axes, in blocks.
     * @return the overlapping section keys.
     */
    public static Set<SectionKey> sectionsAround(double centerX, double centerY, double centerZ,
                                                 int radiusBlocks) {
        return sectionsAround(centerX, centerY, centerZ, radiusBlocks, radiusBlocks);
    }

    /**
     * Computes sections overlapping a box window with separate horizontal and
     * vertical radii. Use a smaller {@code vRadiusBlocks} than
     * {@code hRadiusBlocks} so the player at extreme Y (open sky, deep
     * underground) does not activate columns of empty sections above and below.
     *
     * @param centerX       window centre world X.
     * @param centerY       window centre world Y.
     * @param centerZ       window centre world Z.
     * @param hRadiusBlocks half-extent of the window in X and Z, in blocks.
     * @param vRadiusBlocks half-extent of the window in Y, in blocks.
     * @return the overlapping section keys.
     */
    public static Set<SectionKey> sectionsAround(double centerX, double centerY, double centerZ,
                                                 int hRadiusBlocks, int vRadiusBlocks) {
        Set<SectionKey> result = new HashSet<>();
        int minSX = Math.floorDiv((int) Math.floor(centerX - hRadiusBlocks), SECTION_SIZE);
        int maxSX = Math.floorDiv((int) Math.floor(centerX + hRadiusBlocks), SECTION_SIZE);
        int minSY = Math.floorDiv((int) Math.floor(centerY - vRadiusBlocks), SECTION_SIZE);
        int maxSY = Math.floorDiv((int) Math.floor(centerY + vRadiusBlocks), SECTION_SIZE);
        int minSZ = Math.floorDiv((int) Math.floor(centerZ - hRadiusBlocks), SECTION_SIZE);
        int maxSZ = Math.floorDiv((int) Math.floor(centerZ + hRadiusBlocks), SECTION_SIZE);

        for (int sx = minSX; sx <= maxSX; sx++) {
            for (int sy = minSY; sy <= maxSY; sy++) {
                for (int sz = minSZ; sz <= maxSZ; sz++) {
                    result.add(new SectionKey(sx, sy, sz));
                }
            }
        }
        return result;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Bake submission & completion
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Submits up to {@link #MAX_BAKES_PER_TICK} dirty sections to the bake
     * pool per call. Block sampling runs on the tick thread here; capping the
     * submissions per tick prevents a large burst of new sections (e.g. the
     * player entering a new area or flying to an extreme Y) from blocking the
     * tick thread for multiple milliseconds at once. Sections not processed
     * this tick stay in {@code dirty} and are submitted on the next tick.
     */
    private void submitDirty(Set<SectionKey> activeSections) {
        if (dirty.isEmpty()) {
            return;
        }

        /*
         * Snapshot the dirty set for ordered iteration. We remove sections
         * individually as they are submitted rather than clearing the whole set
         * upfront, so un-submitted sections persist into the next tick.
         */
        List<SectionKey> snapshot = new ArrayList<>(dirty);
        int submitted = 0;

        for (SectionKey key : snapshot) {
            if (submitted >= MAX_BAKES_PER_TICK) {
                break;
            }

            // Skip sections that have since left the window or lost terrain.
            if (!activeSections.contains(key) || !isSectionColumnLoaded(key)) {
                dirty.remove(key);
                continue;
            }
            if (!inFlight.add(key)) {
                /*
                 * A bake is already running for this section; it will be
                 * re-dirtied after it completes if the terrain changed again.
                 */
                dirty.remove(key);
                continue;
            }

            dirty.remove(key);
            submitted++;

            int[] mergeKey = new int[SECTION_SIZE * SECTION_SIZE * SECTION_SIZE];
            PhysicsMaterialType[] materials =
                    new PhysicsMaterialType[SECTION_SIZE * SECTION_SIZE * SECTION_SIZE];
            sampleSection(key, mergeKey, materials);

            bakeExecutor.execute(() -> runBake(key, mergeKey, materials));
        }
    }

    /**
     * Reads a section's blocks from the world into the merge-key and material
     * grids. Runs on the tick thread. A cell's merge key is its material ordinal
     * plus one (so air stays {@code 0}); merging on material keeps each merged box
     * single-material.
     */
    private void sampleSection(SectionKey key, int[] mergeKey, PhysicsMaterialType[] materials) {
        int baseX = key.x() * SECTION_SIZE;
        int baseY = key.y() * SECTION_SIZE;
        int baseZ = key.z() * SECTION_SIZE;

        for (int lz = 0; lz < SECTION_SIZE; lz++) {
            for (int ly = 0; ly < SECTION_SIZE; ly++) {
                for (int lx = 0; lx < SECTION_SIZE; lx++) {
                    short blockId = world.getBlockId(
                            new BlockPos(baseX + lx, baseY + ly, baseZ + lz));
                    if (blockId == 0) {
                        continue;
                    }
                    Block block = BlockRegistry.getByNumericId(blockId);
                    if (block == null || !block.isCollidable()) {
                        continue;
                    }
                    PhysicsMaterialType material = block.getPhysicsMaterial();
                    int idx = lx + SECTION_SIZE * (ly + SECTION_SIZE * lz);
                    mergeKey[idx] = material.ordinal() + 1;
                    materials[idx] = material;
                }
            }
        }
    }

    /**
     * Worker body: greedy-merge the sampled grid and build the native compound,
     * then hand the result back to the tick thread via the completion queue.
     */
    private void runBake(SectionKey key, int[] mergeKey, PhysicsMaterialType[] materials) {
        try {
            List<GreedyBoxMesher.Box> boxes =
                    GreedyBoxMesher.merge(SECTION_SIZE, mergeKey, materials);
            ChunkCollisionShape shape = ChunkCollisionShape.bake(boxes);
            completed.add(new BakeResult(key, shape));
        } catch (Throwable t) {
            LOG.error("[ChunkCollision] - Error - Bake failed for section {}", key, t);
            completed.add(new BakeResult(key, null));
        }
    }

    /**
     * Installs finished bakes on the tick thread: creates a body for a new
     * section, or swaps the shape of an existing one. Bakes for sections no
     * longer active are discarded and their native shape released.
     */
    private void installCompleted(Set<SectionKey> activeSections) {
        BakeResult result;
        while ((result = completed.poll()) != null) {
            SectionKey key = result.key();
            inFlight.remove(key);

            ChunkCollisionShape shape = result.shape();
            if (shape == null) {
                // Bake failed; nothing to install.
                continue;
            }

            /*
             * Discard bakes for sections that left the window while baking, or
             * that produced no geometry.
             */
            if (!activeSections.contains(key) || shape.isEmpty()) {
                shape.close();
                Section stale = sections.remove(key);
                if (stale != null) {
                    destroyBody(stale);
                    removedThisTick++;
                }
                continue;
            }

            Section existing = sections.get(key);
            if (existing == null) {
                createSection(key, shape);
            } else {
                swapSection(existing, shape);
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Body lifecycle
    // ═══════════════════════════════════════════════════════════════════════

    /** Creates a new static body for a freshly baked section shape. */
    private void createSection(SectionKey key, ChunkCollisionShape shape) {
        BodyInterface bodies = physics.bodyInterface();
        ShapeRefC ref = shape.shape();

        RVec3 origin = new RVec3(
                key.x() * SECTION_SIZE, key.y() * SECTION_SIZE, key.z() * SECTION_SIZE);
        BodyCreationSettings settings = new BodyCreationSettings(
                ref, origin, Quat.sIdentity(), EMotionType.Static, PhysicsLayers.OBJECT_STATIC);

        int bodyId = bodies.createAndAddBody(settings, EActivation.DontActivate);
        settings.close();

        Section section = new Section(key, bodyId, shape);
        sections.put(key, section);
        registerMaterials(section);
        builtThisTick++;
    }

    /** Swaps an existing section's body to a newly baked shape, releasing the old. */
    private void swapSection(Section section, ChunkCollisionShape newShape) {
        BodyInterface bodies = physics.bodyInterface();

        unregisterMaterials(section);

        bodies.setShape(section.bodyId(), newShape.shape(), false, EActivation.DontActivate);

        ChunkCollisionShape old = section.shape();
        section.setShape(newShape);
        registerMaterials(section);

        old.close();
    }

    /** Removes a section's body and releases its shape. */
    private void removeSection(SectionKey key) {
        Section section = sections.remove(key);
        if (section == null) {
            return;
        }
        destroyBody(section);
        removedThisTick++;
    }

    private void destroyBody(Section section) {
        BodyInterface bodies = physics.bodyInterface();
        unregisterMaterials(section);
        bodies.removeBody(section.bodyId());
        bodies.destroyBody(section.bodyId());
        section.shape().close();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Material registration
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Registers a section body's sub-shape materials with the contact listener so
     * dynamic bodies get per-box friction. Keyed by body id; the listener
     * resolves the sub-shape index on contact.
     */
    private void registerMaterials(Section section) {
        physics.contactListener().registerCompound(section.bodyId(), section.shape());
    }

    private void unregisterMaterials(Section section) {
        physics.contactListener().unregisterBody(section.bodyId());
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Edits
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Marks the section containing an edited block dirty so it is rebuilt on the
     * next {@link #tick()}. Coalesces: repeated edits to a section before it
     * rebuilds enqueue it once.
     *
     * @param pos the edited block position.
     */
    public void invalidateAt(BlockPos pos) {
        SectionKey key = new SectionKey(
                Math.floorDiv(pos.getX(), SECTION_SIZE),
                Math.floorDiv(pos.getY(), SECTION_SIZE),
                Math.floorDiv(pos.getZ(), SECTION_SIZE));
        /*
         * Only rebuild sections that are (or were) resident; distant edits are
         * picked up naturally when the section next enters the active window.
         */
        if (sections.containsKey(key) || inFlight.contains(key)) {
            dirty.add(key);
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Loaded check
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Tests whether the chunk column(s) under a section have finished generating,
     * so bodies are never baked against all-air placeholder terrain.
     */
    private boolean isSectionColumnLoaded(SectionKey key) {
        int minX = key.x() * SECTION_SIZE;
        int minZ = key.z() * SECTION_SIZE;
        int maxX = minX + SECTION_SIZE - 1;
        int maxZ = minZ + SECTION_SIZE - 1;
        return world.isChunkLoaded(minX, minZ)
                && world.isChunkLoaded(maxX, minZ)
                && world.isChunkLoaded(minX, maxZ)
                && world.isChunkLoaded(maxX, maxZ);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Teardown & stats
    // ═══════════════════════════════════════════════════════════════════════

    /** Removes all section bodies and shapes. */
    public void clear() {
        List<SectionKey> keys = new ArrayList<>(sections.keySet());
        for (SectionKey key : keys) {
            removeSection(key);
        }
        dirty.clear();

        // Drain and release any completed-but-uninstalled bakes.
        BakeResult result;
        while ((result = completed.poll()) != null) {
            if (result.shape() != null) {
                result.shape().close();
            }
        }
        LOG.info("[ChunkCollision] - Clear - All section bodies removed");
    }

    /** Shuts down the bake pool and releases all resources. */
    public void shutdown() {
        bakeExecutor.shutdownNow();
        clear();
        LOG.info("[ChunkCollision] - Shutdown - Chunk collision manager released");
    }

    /** @return the number of section bodies currently resident. */
    public int residentSectionCount() {
        return sections.size();
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Section
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * A resident section: its key, its Jolt body id, and its current baked shape.
     * Mutable only in that its shape is swapped on rebuild.
     */
    private static final class Section {
        private final SectionKey key;
        private final int bodyId;
        private ChunkCollisionShape shape;

        Section(SectionKey key, int bodyId, ChunkCollisionShape shape) {
            this.key = key;
            this.bodyId = bodyId;
            this.shape = shape;
        }

        SectionKey key() {
            return key;
        }

        int bodyId() {
            return bodyId;
        }

        ChunkCollisionShape shape() {
            return shape;
        }

        void setShape(ChunkCollisionShape shape) {
            this.shape = shape;
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // BakeResult
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * A completed bake handed from a worker to the tick thread.
     *
     * @param key   the section that was baked.
     * @param shape the baked shape, or {@code null} if the bake failed.
     */
    private record BakeResult(SectionKey key, ChunkCollisionShape shape) {
    }

    // ═══════════════════════════════════════════════════════════════════════
    // SectionKey
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * An immutable key identifying a {@link #SECTION_SIZE}-cubed section by its
     * section-space coordinates (world coordinate divided by {@link #SECTION_SIZE}).
     *
     * @param x section-space X.
     * @param y section-space Y.
     * @param z section-space Z.
     */
    public record SectionKey(int x, int y, int z) {
    }

    // ═══════════════════════════════════════════════════════════════════════
    // CollisionBakeThreadFactory
    // ═══════════════════════════════════════════════════════════════════════

    /** Names bake-pool threads and marks them daemon so they never block exit. */
    private static final class CollisionBakeThreadFactory implements ThreadFactory {
        private int counter = 0;

        @Override
        public synchronized Thread newThread(Runnable r) {
            Thread thread = new Thread(r, "strata-collision-bake-" + (counter++));
            thread.setDaemon(true);
            return thread;
        }
    }
}
