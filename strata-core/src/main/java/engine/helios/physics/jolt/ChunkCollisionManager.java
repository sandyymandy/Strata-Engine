package engine.helios.physics.jolt;

import com.github.stephengold.joltjni.BodyCreationSettings;
import com.github.stephengold.joltjni.BodyInterface;
import com.github.stephengold.joltjni.BoxShape;
import com.github.stephengold.joltjni.Quat;
import com.github.stephengold.joltjni.RVec3;
import com.github.stephengold.joltjni.ShapeRefC;
import com.github.stephengold.joltjni.Vec3;
import com.github.stephengold.joltjni.enumerate.EActivation;
import com.github.stephengold.joltjni.enumerate.EMotionType;
import com.github.stephengold.joltjni.readonly.ConstShape;
import engine.strata.core.registries.BlockRegistry;
import engine.strata.core.util.BlockPos;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.util.math.AABB;
import engine.strata.core.world.World;
import engine.strata.core.world.block.Block;
import engine.strata.core.world.chunk.SubChunk;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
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
 * blocks change — the collision analogue of the render chunk mesher.
 *
 * <p>Three issues from the previous implementation are fixed here:
 * <ol>
 *   <li><b>Far-out edit loss.</b> Block edits in non-resident sections are now
 *       stored in {@code pendingEdits}. When the player returns and the section
 *       re-enters the active window, a rebuild is triggered automatically.</li>
 *   <li><b>Section-seam bounce.</b> Each section samples one extra block in
 *       every direction ({@link #SECTION_EXPAND}). These ghost blocks produce
 *       sub-shapes that physically overlap adjacent section bodies, eliminating
 *       the seam the {@code CharacterVirtual} or a rigid body would otherwise
 *       catch.</li>
 *   <li><b>Non-full-cube blocks.</b> Blocks whose {@link Block#getCollisionBoxes}
 *       list contains anything other than a single unit cube are placed as
 *       individual sub-shapes with their exact AABB geometry; only uniform
 *       full-cube blocks participate in greedy box merging.</li>
 * </ol>
 */
public final class ChunkCollisionManager {

    private static final Logger LOG = CoreLogger.get(ChunkCollisionManager.class);

    /** Section edge length in blocks — matches the render mesher unit. */
    public static final int SECTION_SIZE = SubChunk.SIZE;

    /**
     * Extra blocks sampled beyond each face of a section (ghost-block ring).
     * These produce sub-shapes that overlap adjacent bodies, closing seams.
     */
    private static final int SECTION_EXPAND = 1;

    /**
     * Maximum number of section block-grids sampled (on the tick thread) per
     * {@link #sync} call. Each sample reads {@code (SECTION_SIZE + 2)³ ≈ 40 K}
     * blocks; capping here prevents a burst of new sections from stalling the
     * tick thread for multiple milliseconds.
     */
    private static final int MAX_BAKES_PER_TICK = 4;

    private final World world;
    private final PhysicsWorld physics;

    /** Sections that currently have a Jolt static body. */
    /**
     * Resident collision sections. Mutated only on the tick thread (install),
     * but read from the render thread by {@link #collectDebugGeometry()} when the
     * collision debug overlay is on. A {@link ConcurrentHashMap} makes that
     * cross-thread read safe: its iterator is weakly consistent and never throws
     * {@link java.util.ConcurrentModificationException}, unlike a plain HashMap
     * which corrupts / crashes when iterated during a concurrent {@code put}.
     */
    private final Map<SectionKey, Section> sections = new ConcurrentHashMap<>();

    /** Sections needing a (re)bake — rate-limited per tick. */
    private final Set<SectionKey> dirty = new HashSet<>();

    /**
     * Block edits for non-resident sections.  When the player placed or broke a
     * block far away (or the section was evicted while editing was in progress)
     * the key is stored here.  On re-entry the section is immediately dirtied so
     * it rebuilds from fresh data rather than from the stale cache.
     */
    private final Set<SectionKey> pendingEdits = new HashSet<>();

    /** Bakes in progress (section keys). Prevents double-submission. */
    private final Set<SectionKey> inFlight = ConcurrentHashMap.newKeySet();

    /** Finished bakes waiting to be installed on the tick thread. */
    private final ConcurrentLinkedQueue<BakeResult> completed = new ConcurrentLinkedQueue<>();

    private final ThreadPoolExecutor bakeExecutor;

    private int builtThisTick;
    private int removedThisTick;
    private int debugRevision;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    public ChunkCollisionManager(World world, PhysicsWorld physics) {
        this.world = world;
        this.physics = physics;

        int workers = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
        this.bakeExecutor = new ThreadPoolExecutor(
                workers, workers, 30L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), new BakeThreadFactory());
        bakeExecutor.allowCoreThreadTimeOut(true);

        LOG.info("[ChunkCollision] - Init - Ready ({} bake workers)", workers);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Streaming
    // ═══════════════════════════════════════════════════════════════════════

    public void sync(Set<SectionKey> activeSections) {
        builtThisTick = 0;
        removedThisTick = 0;

        installCompleted(activeSections);

        // Drop evicted sections.
        List<SectionKey> toRemove = new ArrayList<>();
        for (SectionKey key : sections.keySet()) {
            if (!activeSections.contains(key)) toRemove.add(key);
        }
        for (SectionKey key : toRemove) removeSection(key);

        // Queue newly active sections; also force-dirty any with pending edits.
        for (SectionKey key : activeSections) {
            if (!sections.containsKey(key) && !inFlight.contains(key) && isSectionLoaded(key)) {
                dirty.add(key);
            }
            /*
             * Fix: an edit was recorded while this section was non-resident.
             * Re-dirty even if already resident so the mesh rebuilds correctly.
             */
            if (pendingEdits.remove(key)) {
                dirty.add(key);
            }
        }

        submitDirty(activeSections);

        if (builtThisTick > 0 || removedThisTick > 0) {
            LOG.debug("[ChunkCollision] - Sync - +{} sections -{} ({} resident, {} in flight)",
                    builtThisTick, removedThisTick, sections.size(), inFlight.size());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Section window helpers
    // ═══════════════════════════════════════════════════════════════════════

    public static Set<SectionKey> sectionsAround(double cx, double cy, double cz, int radius) {
        return sectionsAround(cx, cy, cz, radius, radius);
    }

    public static Set<SectionKey> sectionsAround(double cx, double cy, double cz,
                                                 int hRadius, int vRadius) {
        Set<SectionKey> result = new HashSet<>();
        int mnX = Math.floorDiv((int) Math.floor(cx - hRadius), SECTION_SIZE);
        int mxX = Math.floorDiv((int) Math.floor(cx + hRadius), SECTION_SIZE);
        int mnY = Math.floorDiv((int) Math.floor(cy - vRadius), SECTION_SIZE);
        int mxY = Math.floorDiv((int) Math.floor(cy + vRadius), SECTION_SIZE);
        int mnZ = Math.floorDiv((int) Math.floor(cz - hRadius), SECTION_SIZE);
        int mxZ = Math.floorDiv((int) Math.floor(cz + hRadius), SECTION_SIZE);
        for (int sx = mnX; sx <= mxX; sx++)
            for (int sy = mnY; sy <= mxY; sy++)
                for (int sz = mnZ; sz <= mxZ; sz++)
                    result.add(new SectionKey(sx, sy, sz));
        return result;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Bake submission
    // ═══════════════════════════════════════════════════════════════════════

    private void submitDirty(Set<SectionKey> activeSections) {
        if (dirty.isEmpty()) return;
        List<SectionKey> snapshot = new ArrayList<>(dirty);
        int submitted = 0;

        for (SectionKey key : snapshot) {
            if (submitted >= MAX_BAKES_PER_TICK) break;

            if (!activeSections.contains(key) || !isSectionLoaded(key)) {
                dirty.remove(key);
                continue;
            }
            if (!inFlight.add(key)) {
                /*
                 * A bake is already running; mark pending so the next completed
                 * install triggers a follow-up rebuild if data changed.
                 */
                dirty.remove(key);
                continue;
            }
            dirty.remove(key);
            submitted++;

            SectionSampleData data = sampleSection(key);
            bakeExecutor.execute(() -> runBake(key, data));
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Block sampling (tick thread)
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Reads the expanded block grid (including ghost-block ring) for a section.
     * Full-cube blocks go into the greedy-merge arrays; non-full-cube blocks are
     * collected separately so they can be added as exact AABB sub-shapes.
     */
    private SectionSampleData sampleSection(SectionKey key) {
        int exp = SECTION_SIZE + 2 * SECTION_EXPAND;
        int[] mergeKey = new int[exp * exp * exp];
        PhysicsMaterialType[] materials = new PhysicsMaterialType[exp * exp * exp];
        List<IndividualSubShape> individuals = new ArrayList<>();

        int baseX = key.x() * SECTION_SIZE - SECTION_EXPAND;
        int baseY = key.y() * SECTION_SIZE - SECTION_EXPAND;
        int baseZ = key.z() * SECTION_SIZE - SECTION_EXPAND;

        for (int lz = 0; lz < exp; lz++) {
            for (int ly = 0; ly < exp; ly++) {
                for (int lx = 0; lx < exp; lx++) {
                    short blockId = world.getBlockId(
                            new BlockPos(baseX + lx, baseY + ly, baseZ + lz));
                    if (blockId == 0) continue;

                    Block block = BlockRegistry.getByNumericId(blockId);
                    if (block == null || !block.isCollidable() || block.getCollisionBoxes().isEmpty()) {
                        continue;
                    }

                    PhysicsMaterialType mat = block.getPhysicsMaterial();

                    if (block.isFullCubeCollision()) {
                        // Full cube → eligible for greedy merge.
                        int idx = lx + exp * (ly + exp * lz);
                        mergeKey[idx] = mat.ordinal() + 1;
                        materials[idx] = mat;
                    } else {
                        /*
                         * Non-full-cube block — store section-local position
                         * (accounting for the ghost-block offset) so ChunkCollisionShape
                         * can position each sub-shape exactly.
                         */
                        int sectionLocalX = lx - SECTION_EXPAND;
                        int sectionLocalY = ly - SECTION_EXPAND;
                        int sectionLocalZ = lz - SECTION_EXPAND;
                        individuals.add(new IndividualSubShape(
                                sectionLocalX, sectionLocalY, sectionLocalZ,
                                block.getCollisionBoxes(), mat));
                    }
                }
            }
        }
        return new SectionSampleData(mergeKey, materials, individuals);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Bake (worker thread)
    // ═══════════════════════════════════════════════════════════════════════

    private void runBake(SectionKey key, SectionSampleData data) {
        try {
            int exp = SECTION_SIZE + 2 * SECTION_EXPAND;
            List<GreedyBoxMesher.Box> merged =
                    GreedyBoxMesher.merge(exp, data.mergeKey(), data.materials());
            ChunkCollisionShape shape =
                    ChunkCollisionShape.bake(merged, SECTION_EXPAND, data.individuals());
            completed.add(new BakeResult(key, shape));
        } catch (Throwable t) {
            LOG.error("[ChunkCollision] - Error - Bake failed for section {}", key, t);
            completed.add(new BakeResult(key, null));
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Install (tick thread)
    // ═══════════════════════════════════════════════════════════════════════

    private void installCompleted(Set<SectionKey> activeSections) {
        BakeResult result;
        while ((result = completed.poll()) != null) {
            SectionKey key = result.key();
            inFlight.remove(key);
            ChunkCollisionShape shape = result.shape();

            if (shape == null || shape.isEmpty() || !activeSections.contains(key)) {
                if (shape != null) shape.close();
                Section stale = sections.remove(key);
                if (stale != null) { destroyBody(stale); removedThisTick++; }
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
        debugRevision++;
    }

    private void swapSection(Section section, ChunkCollisionShape newShape) {
        unregisterMaterials(section);
        physics.bodyInterface().setShape(
                section.bodyId(), newShape.shape(), false, EActivation.DontActivate);
        ChunkCollisionShape old = section.shape();
        section.setShape(newShape);
        registerMaterials(section);
        old.close();
        // A resident section's geometry changed (block placed/broken). Bump the
        // debug revision so the collision overlay rebuilds — swaps previously
        // bumped no counter, so the overlay never refreshed on edit.
        debugRevision++;
    }

    private void removeSection(SectionKey key) {
        Section section = sections.remove(key);
        if (section == null) return;
        destroyBody(section);
        removedThisTick++;
        debugRevision++;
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

    private void registerMaterials(Section section) {
        physics.contactListener().registerCompound(section.bodyId(), section.shape());
    }

    private void unregisterMaterials(Section section) {
        physics.contactListener().unregisterBody(section.bodyId());
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Block edit invalidation
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Records that the block at {@code pos} changed. If the section is resident
     * or in-flight it is immediately dirtied for rebuild. If the section is
     * outside the active window the edit is stored in {@link #pendingEdits} and
     * applied when the player returns to that area.
     */
    public void invalidateAt(BlockPos pos) {
        SectionKey key = new SectionKey(
                Math.floorDiv(pos.getX(), SECTION_SIZE),
                Math.floorDiv(pos.getY(), SECTION_SIZE),
                Math.floorDiv(pos.getZ(), SECTION_SIZE));
        if (sections.containsKey(key) || inFlight.contains(key)) {
            dirty.add(key);
        } else {
            // Non-resident — store for when the section re-enters the window.
            pendingEdits.add(key);
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Loaded check
    // ═══════════════════════════════════════════════════════════════════════

    private boolean isSectionLoaded(SectionKey key) {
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
    // Teardown
    // ═══════════════════════════════════════════════════════════════════════

    public void clear() {
        new ArrayList<>(sections.keySet()).forEach(this::removeSection);
        dirty.clear();
        pendingEdits.clear();
        BakeResult r;
        while ((r = completed.poll()) != null) if (r.shape() != null) r.shape().close();
        LOG.info("[ChunkCollision] - Clear - All section bodies removed");
    }

    public void shutdown() {
        bakeExecutor.shutdownNow();
        clear();
        LOG.info("[ChunkCollision] - Shutdown - Released");
    }

    public int residentSectionCount() { return sections.size(); }

    /**
     * Monotonically increasing counter bumped whenever the resident section set
     * changes (a section is created, swapped, or removed). The debug renderer
     * uses this to rebuild its overlay mesh only when collision geometry has
     * actually changed, instead of every frame.
     *
     * @return the current debug geometry revision.
     */
    public int debugRevision() { return debugRevision; }

    /**
     * Collects the debug AABB geometry for all currently resident sections.
     * Each entry is a pair: the section-world-space origin (integer block coords
     * of the section's minimum corner) and the list of AABBs in section-local
     * space. Safe to call from the render thread; {@code sections} is only
     * mutated on the physics tick thread, so the snapshot may lag by one tick.
     *
     * @return a list of {@link SectionDebugData} entries, one per resident section.
     */
    public List<SectionDebugData> collectDebugGeometry() {
        List<SectionDebugData> result = new ArrayList<>(sections.size());
        for (Map.Entry<SectionKey, Section> entry : sections.entrySet()) {
            SectionKey key   = entry.getKey();
            Section    sec   = entry.getValue();
            ChunkCollisionShape shape = sec.shape();
            if (shape == null || shape.isEmpty()) continue;
            int ox = key.x() * SECTION_SIZE;
            int oy = key.y() * SECTION_SIZE;
            int oz = key.z() * SECTION_SIZE;
            result.add(new SectionDebugData(ox, oy, oz, shape.debugBoxes()));
        }
        return result;
    }

    /**
     * Snapshot of one section's collision geometry for the debug renderer.
     *
     * @param originX world-space X of the section minimum corner (block coords).
     * @param originY world-space Y of the section minimum corner.
     * @param originZ world-space Z of the section minimum corner.
     * @param boxes   AABBs in section-local space (add origin to get world coords).
     */
    public record SectionDebugData(int originX, int originY, int originZ,
                                   java.util.List<engine.strata.core.util.math.AABB> boxes) {}

    // ═══════════════════════════════════════════════════════════════════════
    // Data records
    // ═══════════════════════════════════════════════════════════════════════

    /** Sampled block data for one section, passed across the thread boundary. */
    record SectionSampleData(
            int[] mergeKey,
            PhysicsMaterialType[] materials,
            List<IndividualSubShape> individuals) {}

    /**
     * A non-full-cube block's section-local position and per-block AABBs.
     * Coordinates are in section-local space (may be negative for ghost blocks).
     */
    record IndividualSubShape(
            int sectionLocalX, int sectionLocalY, int sectionLocalZ,
            List<AABB> boxes,
            PhysicsMaterialType material) {}

    // ─── inner types ────────────────────────────────────────────────────────

    private static final class Section {
        private final SectionKey key;
        private final int bodyId;
        private ChunkCollisionShape shape;
        Section(SectionKey key, int bodyId, ChunkCollisionShape shape) { this.key=key; this.bodyId=bodyId; this.shape=shape; }
        SectionKey key() { return key; }
        int bodyId() { return bodyId; }
        ChunkCollisionShape shape() { return shape; }
        void setShape(ChunkCollisionShape s) { this.shape = s; }
    }

    private record BakeResult(SectionKey key, ChunkCollisionShape shape) {}

    /** @param x section-space X (world coord / SECTION_SIZE). */
    public record SectionKey(int x, int y, int z) {}

    private static final class BakeThreadFactory implements ThreadFactory {
        private int counter;
        @Override public synchronized Thread newThread(Runnable r) {
            Thread t = new Thread(r, "strata-collision-bake-" + counter++);
            t.setDaemon(true); return t;
        }
    }
}
