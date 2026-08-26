package engine.strata.client.render.lod;

import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.helios.rendering.rendering.mesh.ArenaMesh;
import engine.helios.rendering.rendering.mesh.MeshData;
import engine.helios.rendering.rendering.mesh.VertexLayout;
import engine.strata.client.render.MaterialRegistry;
import engine.strata.client.render.chunk.ChunkRenderer;
import engine.strata.client.render.mesh.LodSectionMesher;
import engine.strata.common.network.context.LodSink;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.chunk.SectionPos;
import org.apache.logging.log4j.Logger;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.function.Consumer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Streams and renders the coarse terrain surrounding the full-detail chunk volume, so
 * render distance can reach past the full-detail ceiling without an O(distance³) vertex
 * explosion.
 *
 * <p>Full detail covers the innermost {@link #DEFAULT_LOD_START} chunks; beyond that,
 * terrain is drawn as coarse sections in doubling rings — level 1 (2-chunk sections) out
 * to {@code 2·START}, level 2 (4-chunk) to {@code 4·START}, and so on — so cost grows
 * roughly logarithmically with distance. At or below {@link #DEFAULT_LOD_START} the whole
 * system is inert.
 *
 * <p>Voxels are asked for through a {@link LodSectionSource}, greedy-meshed on a worker
 * thread, and uploaded into the <em>same</em> geometry arena as chunks, so coarse terrain
 * is frustum- and occlusion-culled by the existing path rather than a second one.
 * Streaming runs off the tick thread; uploads and disposal run on the render thread.
 *
 * <p>Three threads share the work, because the voxels are not there when reconciliation
 * decides a section is wanted: reconciliation tracks what is wanted, the build worker
 * asks for what is missing and meshes what is not, and arrivals land on the tick thread.
 *
 * <p>A section ends in one of two final states — it has a mesh, or it resolved
 * <em>empty</em> and draws nothing — and the renderer's promotion gate runs on telling
 * them apart. "Empty" must be said explicitly: a section nobody has mentioned may still
 * be coming, and a coarser section has to keep covering its volume until it is not.
 */
public final class LodManager implements LodSink {

    private static final Logger LOG = CoreLogger.get(LodManager.class);

    /** Smallest full-detail radius the LOD start may be clamped to. */
    public static final int MIN_LOD_START = 4;

    /** Default full-detail radius (in chunks) where coarse LOD begins. */
    public static final int DEFAULT_LOD_START = 8;

    private static final int MAX_LEVEL = SectionPos.MAX_LEVEL;

    /**
     * How far, in sections of its own level, each level reaches inside its shell to act as
     * a placeholder while finer geometry builds (see {@link #update}). Two covers the
     * promotion lag at normal travel speed while keeping coarse sections away from the
     * camera. Raise it if holes reappear when moving very fast; lower it to trim resident
     * section count.
     */
    private static final int PLACEHOLDER_BAND_SECTIONS = 2;

    /**
     * Coarse-section uploads processed per frame — the one number deciding how much of a
     * frame the LOD system may spend on the render thread. Small because each upload is
     * not: a level-4 section spans 512 blocks, and two direct buffers are allocated and
     * filled before the arena sees the geometry. Filling the rings takes proportionally
     * longer, which is the right way round, since nothing beyond the full-detail radius is
     * urgent.
     */
    private static final int MAX_UPLOADS_PER_FRAME = 6;

    /** Frames to defer an arena mesh's disposal past the in-flight window. */
    private static final int RETIREMENT_DELAY_FRAMES = 4;

    /**
     * How many requested sections may be outstanding at once. A cap rather than a rate:
     * the build worker finds a missing section in the time it takes to miss a map lookup,
     * so without one it would ask for every section in every ring inside a single tick,
     * and a connection drops a peer with more than {@code Connection.MAX_PENDING} packets
     * undelivered. Well under that, and deep enough that the far end always has work.
     */
    private static final int MAX_OUTSTANDING_REQUESTS = 512;

    /** How long the build worker waits when it is capped or has nothing to do. */
    private static final long WORKER_IDLE_MS = 10;

    private final LodSectionSource source;
    private final HeliosRenderEngine engine;
    private final LodSectionMesher mesher;

    /** Meshed sections, keyed by packed {@link SectionPos} id. Read on the render thread. */
    private final Map<Long, ArenaMesh> meshes = new ConcurrentHashMap<>();

    /** Uploaded last frame and not yet drawable. Render thread only, unlike {@link #meshes}. */
    private final Map<Long, ArenaMesh> pendingMeshes = new HashMap<>();

    /**
     * Every section currently in range (meshed, building, awaited or resolved-empty),
     * mapped to its nearest chunk distance to the player.
     *
     * <p>The distance is kept rather than recomputed because a build is enqueued twice
     * over its life — when the section comes into range, and again when its voxels
     * arrive — and the second time happens on the tick thread, which has no camera to
     * measure against.
     */
    private final Map<Long, Double> tracked = new ConcurrentHashMap<>();

    /**
     * Voxels that have arrived and not yet been meshed, keyed by section. Written on the
     * tick thread, drained by the build worker; an entry is removed the moment the worker
     * takes it, so this holds the backlog and not a copy of the terrain.
     */
    private final Map<Long, short[]> arrived = new ConcurrentHashMap<>();

    /** Sections asked for and not yet answered, against {@link #MAX_OUTSTANDING_REQUESTS}. */
    private final AtomicInteger outstanding = new AtomicInteger();

    /**
     * Sections whose build finished with no geometry. A <em>final</em> state: they have no
     * mesh and never will, and telling them from sections still building is what lets the
     * renderer decide whether a coarser section may stop covering a volume.
     *
     * <p>Written from two places for the same fact — the tick thread for a section the
     * far end answered as empty, the build worker for one whose voxels meshed to nothing.
     * Read on the render thread.
     */
    private final Set<Long> resolvedEmpty = ConcurrentHashMap.newKeySet();

    /**
     * Sections wanted and not yet asked for, nearest to the player first, so terrain
     * around the camera fills in before distant rings. Priority is the section's chunk
     * distance when it came into range; ties break by request order.
     */
    private final PriorityBlockingQueue<BuildTask> requestQueue = new PriorityBlockingQueue<>();

    /**
     * Sections whose voxels have arrived, waiting to be meshed, in the same order.
     *
     * <p>Separate from {@link #requestQueue} because asking waits on the outstanding
     * cap and meshing waits on nothing. One shared queue would let a section that cannot
     * be asked for yet sit at the head, ahead of sections whose voxels are already in
     * memory, and a full cap would then stall the drawing of terrain that had arrived.
     * The worker always meshes before it asks.
     */
    private final PriorityBlockingQueue<BuildTask> meshQueue = new PriorityBlockingQueue<>();

    private final AtomicLong buildSeq = new AtomicLong();

    private final Queue<BuildResult> uploadQueue = new ConcurrentLinkedQueue<>();
    private final Queue<Long> removalQueue = new ConcurrentLinkedQueue<>();

    private final ArrayDeque<Retired> retired = new ArrayDeque<>();
    private long frameCounter;

    private volatile int renderDistanceChunks;
    private volatile int desiredLodStart = DEFAULT_LOD_START;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread worker;

    private final float[] boundsScratch = new float[6];

    // ===============================================================
    // Construction & Lifecycle
    // ===============================================================

    public LodManager(LodSectionSource source, HeliosRenderEngine engine, MaterialRegistry materials) {
        if (source == null) {
            throw new IllegalArgumentException(
                    "Coarse sections need a source to be asked of");
        }
        this.source = source;
        this.engine = engine;
        this.mesher = new LodSectionMesher(materials);
    }

    /** Starts the LOD build worker. */
    public void start() {
        if (running.compareAndSet(false, true)) {
            worker = new Thread(this::runWorker, "StrataLodBuild");
            worker.setDaemon(true);
            worker.start();
            LOG.info("LOD build worker started");
        }
    }

    /** Whether the render distance reaches past the full-detail radius. */
    public boolean isActive() {
        return renderDistanceChunks > lodStartChunks();
    }

    public void setRenderDistance(int chunks) {
        this.renderDistanceChunks = chunks;
    }

    /**
     * Sets the desired full-detail radius in chunks where coarse LOD begins. Clamped to
     * {@code [MIN_LOD_START, renderDistance]} at use.
     */
    public void setLodStart(int chunks) {
        this.desiredLodStart = chunks;
    }

    /**
     * The effective full-detail radius: the desired start clamped to
     * {@code [MIN_LOD_START, renderDistance]} and rounded down to an even number of
     * chunks. The even alignment is load-bearing — it is what puts each ring's inner
     * boundary ({@code start·2^(L-1)}) on the next-coarser section grid ({@code 2^L}), so
     * the tiling in {@link #update} abuts levels without a straddling overlap.
     */
    public int lodStartChunks() {
        return lodStartChunks(renderDistanceChunks, desiredLodStart);
    }

    /**
     * The same calculation, before there is a manager to ask. The client has to tell the
     * server how much world it wants <em>in its hello</em>, and login completes before the
     * renderer that owns this manager is built. A pure function of two settings, so
     * answering early and answering later cannot disagree.
     */
    public static int lodStartChunks(int renderDistanceChunks, int desiredLodStart) {
        int clamped = Math.max(MIN_LOD_START,
                Math.min(desiredLodStart, Math.max(MIN_LOD_START, renderDistanceChunks)));
        return clamped & ~1;
    }

    // ===============================================================
    // Streaming (off the tick thread)
    // ===============================================================

    /**
     * Reconciles the resident coarse-section set with the doubling rings around the
     * camera, enqueuing builds for newly in-range sections and removals for those now out
     * of range. Runs on the world's streaming thread.
     */
    public void update(double camX, double camY, double camZ) {
        int rd = renderDistanceChunks;
        int start = lodStartChunks();
        if (rd <= start) {
            if (!tracked.isEmpty()) {
                for (long key : tracked.keySet()) {
                    removalQueue.offer(key);
                }
                tracked.clear();
                arrived.clear();
                resolvedEmpty.clear();
            }
            return;
        }

        int ccx = Math.floorDiv((int) Math.floor(camX), Chunk.SIZE);
        int ccy = Math.floorDiv((int) Math.floor(camY), Chunk.SIZE);
        int ccz = Math.floorDiv((int) Math.floor(camZ), Chunk.SIZE);

        /*
         * Aligned subtractive tiling. Each level owns a Chebyshev shell of chunk radii
         * [start·2^(L-1), start·2^L), and a section belongs to the level whose shell
         * contains the Chebyshev distance to its NEAREST chunk — so every point in space
         * is owned by exactly one level, and nothing overlaps to Z-fight. `start` being
         * even makes each inner boundary a multiple of the next-coarser section span, so
         * a level's inner face coincides with the finer level's outer face with neither a
         * straddling section nor a gap. The spherical `rd` cap keeps the outermost ring
         * out of the render-distance cube's corners. The map value is the nearest
         * Euclidean chunk distance, used as the nearest-first priority.
         */
        Map<Long, Double> desired = new HashMap<>();
        for (int level = 1; level <= MAX_LEVEL; level++) {
            /*
             * Each level reaches a short way inside its own shell — the placeholder band.
             * Promotion replaces one section with eight finer ones, and the window between
             * dropping the one and finishing the eight is a hole unless the coarse section
             * stays resident just inside the boundary.
             *
             * Narrow on purpose: a level-4 section spans 512 blocks, so a band reaching to
             * the camera would wrap the player in a giant coarse box whenever one
             * descendant was still building. At two sections the nearest section of level
             * L can never come closer than 2^L·(start/2 - 2) chunks.
             */
            int nominalInner = start << (level - 1);
            if (nominalInner >= rd) {
                break;
            }
            int outer = start << level;
            int stepChunks = 1 << level;                // chunks per section on an axis
            int inner = Math.max(0, nominalInner - stepChunks * PLACEHOLDER_BAND_SECTIONS);
            int scx = Math.floorDiv(ccx, stepChunks);
            int scy = Math.floorDiv(ccy, stepChunks);
            int scz = Math.floorDiv(ccz, stepChunks);
            int radiusSections = outer / stepChunks + 2;

            for (int sy = scy - radiusSections; sy <= scy + radiusSections; sy++) {
                int nearY = axisNear(ccy, sy, stepChunks);
                for (int sz = scz - radiusSections; sz <= scz + radiusSections; sz++) {
                    int nearZ = axisNear(ccz, sz, stepChunks);
                    for (int sx = scx - radiusSections; sx <= scx + radiusSections; sx++) {
                        int nearX = axisNear(ccx, sx, stepChunks);
                        // Chebyshev distance to the section's nearest chunk selects
                        // the single owning level; the shells partition [start, inf).
                        int nearCheb = Math.max(nearX, Math.max(nearY, nearZ));
                        if (nearCheb < inner || nearCheb >= outer) {
                            continue;
                        }
                        // Spherical render-distance cap on the true (Euclidean) range.
                        double near = Math.sqrt((double) nearX * nearX
                                + (double) nearY * nearY + (double) nearZ * nearZ);
                        if (near >= rd) {
                            continue;
                        }
                        desired.put(SectionPos.pack(level, sx, sy, sz), near);
                    }
                }
            }
        }

        for (Map.Entry<Long, Double> entry : desired.entrySet()) {
            if (tracked.putIfAbsent(entry.getKey(), entry.getValue()) == null) {
                requestQueue.offer(new BuildTask(entry.getKey(), entry.getValue(),
                        buildSeq.getAndIncrement()));
            }
        }
        for (Iterator<Long> it = tracked.keySet().iterator(); it.hasNext(); ) {
            long key = it.next();
            if (!desired.containsKey(key)) {
                removalQueue.offer(key);
                arrived.remove(key);
                it.remove();
            }
        }
    }

    /** Nearest chunk distance, on one axis, from the player chunk to a section's chunk span. */
    private static int axisNear(int playerChunk, int sectionCoord, int stepChunks) {
        int lo = sectionCoord * stepChunks;
        int hi = lo + stepChunks - 1;
        if (playerChunk < lo) {
            return lo - playerChunk;
        }
        if (playerChunk > hi) {
            return playerChunk - hi;
        }
        return 0;
    }

    // ===============================================================
    // Build worker
    // ===============================================================

    /**
     * Meshes what has arrived, and asks for what has not. Meshing comes first every time
     * round: it is the half that turns into something visible and the half that never has
     * to wait.
     */
    private void runWorker() {
        while (running.get()) {
            BuildTask ready = meshQueue.poll();
            if (ready != null) {
                meshSection(ready);
                continue;
            }
            BuildTask wanted = requestQueue.poll();
            if (wanted == null) {
                sleep(WORKER_IDLE_MS);
                continue;
            }
            requestSection(wanted);
        }
    }

    /** Greedy-meshes an arrived section and queues the result for upload. */
    private void meshSection(BuildTask task) {
        long key = task.key();
        short[] voxels = arrived.remove(key);
        if (voxels == null || !tracked.containsKey(key)) {
            return; // went out of range, or an earlier answer already meshed it
        }
        try {
            SectionPos pos = SectionPos.fromLong(key);
            LodSectionMesher.Result result = mesher.mesh(voxels, pos.level(),
                    pos.originBlockX(), pos.originBlockY(), pos.originBlockZ());
            if (result != null) {
                uploadQueue.offer(new BuildResult(key, result));
            } else {
                resolvedEmpty.add(key); // meshed to nothing: a final state
            }
        } catch (RuntimeException e) {
            LOG.error("Failed building a coarse section", e);
        }
    }

    /**
     * Asks for a section's voxels, or puts the task back when too much is already
     * outstanding. Re-queued rather than dropped, so being capped delays a section instead
     * of leaving a permanent hole in a ring.
     */
    private void requestSection(BuildTask task) {
        if (!tracked.containsKey(task.key())) {
            return; // went out of range while queued
        }
        if (outstanding.get() >= MAX_OUTSTANDING_REQUESTS) {
            requestQueue.offer(task);
            sleep(WORKER_IDLE_MS);
            return;
        }
        SectionPos pos = SectionPos.fromLong(task.key());
        outstanding.incrementAndGet();
        source.request(pos.level(), pos.x(), pos.y(), pos.z());
    }

    // ===============================================================
    // Arrivals (on the tick thread)
    // ===============================================================

    /**
     * Takes a section's downsampled block ids and schedules the build that will mesh them.
     */
    public void acceptSection(int level, int x, int y, int z, short[] voxels) {
        long key = SectionPos.pack(level, x, y, z);
        answered();
        Double priority = tracked.get(key);
        if (priority == null) {
            return; // asked for it, then walked out of range before it came
        }
        arrived.put(key, voxels);
        meshQueue.offer(new BuildTask(key, priority, buildSeq.getAndIncrement()));
    }

    /**
     * Records that a section holds nothing — a final state, recorded here rather than
     * discovered by the worker, since there is nothing to mesh. Without it, a volume whose
     * sections are all awaited and one whose sections are all empty are indistinguishable,
     * and the renderer must treat both as unfinished forever.
     */
    public void acceptEmptySection(int level, int x, int y, int z) {
        long key = SectionPos.pack(level, x, y, z);
        answered();
        if (tracked.containsKey(key)) {
            resolvedEmpty.add(key);
        }
    }

    /**
     * Counts one answer off the outstanding total, floored at zero: an answer to something
     * this manager did not ask for must not leave the cap permanently mis-counted in the
     * direction that lets it be exceeded.
     */
    private void answered() {
        outstanding.updateAndGet(pending -> pending > 0 ? pending - 1 : 0);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ===============================================================
    // Render-thread upload / disposal
    // ===============================================================

    /** Advances the frame counter and disposes retired meshes past the in-flight window. */
    public void beginFrame() {
        frameCounter++;
        while (!retired.isEmpty() && retired.peekFirst().disposeAtFrame <= frameCounter) {
            retired.pollFirst().mesh.dispose();
        }
        publishUploaded();
    }

    /**
     * Makes the previous frame's uploads drawable. Called once the staging ring has
     * confirmed those copies complete, so the wait is satisfied before it is made.
     */
    private void publishUploaded() {
        if (pendingMeshes.isEmpty()) {
            return;
        }
        for (Map.Entry<Long, ArenaMesh> entry : pendingMeshes.entrySet()) {
            ArenaMesh previous = meshes.put(entry.getKey(), entry.getValue());
            if (previous != null) {
                retire(previous);
            }
        }
        pendingMeshes.clear();
    }

    /**
     * Uploads finished coarse meshes into the arena and disposes sections that fell
     * out of range. Render thread, outside the frame's record window.
     */
    public void processUploads() {
        for (int i = 0; i < MAX_UPLOADS_PER_FRAME; i++) {
            BuildResult br = uploadQueue.poll();
            if (br == null) {
                break;
            }
            if (!tracked.containsKey(br.key)) {
                continue; // out of range now; drop the build
            }
            ArenaMesh mesh = engine.uploadChunkGeometry(toMeshData(br.result),
                    br.result.bounds()[0], br.result.bounds()[1], br.result.bounds()[2],
                    br.result.bounds()[3], br.result.bounds()[4], br.result.bounds()[5]);
            if (mesh != null) {
                /*
                 * Held back a frame: the copy filling this mesh is submitted at the end of
                 * the frame and not waited on, so the geometry is not on the GPU until the
                 * next one. The section it replaces keeps drawing meanwhile.
                 */
                pendingMeshes.put(br.key, mesh);
            } else {
                /*
                 * Out of room in the arena or in this frame's staging slot. Put the build
                 * back rather than drop it: nothing rebuilds a section whose voxels have
                 * not changed, so a dropped one is permanently missing.
                 */
                uploadQueue.offer(br);
                break;
            }
        }

        Long removal;
        while ((removal = removalQueue.poll()) != null) {
            resolvedEmpty.remove(removal);
            ArenaMesh mesh = meshes.remove(removal);
            if (mesh != null) {
                retire(mesh);
            }
            ArenaMesh notYetShown = pendingMeshes.remove(removal);
            if (notYetShown != null) {
                retire(notYetShown);
            }
        }
    }

    /**
     * Passes each resident coarse mesh to the consumer for draw submission; the caller
     * frustum-culls and submits through the batched arena channel. Render thread.
     */
    public void forEachMesh(Consumer<ArenaMesh> consumer) {
        for (ArenaMesh mesh : meshes.values()) {
            consumer.accept(mesh);
        }
    }

    /**
     * Passes each resident coarse mesh with its packed {@link SectionPos} key, which the
     * renderer's coverage dedup uses to recover the section's level and chunk footprint
     * and drop anything overlapping chunks already drawn at full detail. Render thread.
     */
    public void forEachMeshEntry(ChunkRenderer.LodMeshVisitor visitor) {
        for (Map.Entry<Long, ArenaMesh> entry : meshes.entrySet()) {
            visitor.visit(entry.getKey(), entry.getValue());
        }
    }

    /**
     * Visits each resident coarse section (level and section coordinate), for the
     * LOD-border debug overlay. Render thread.
     */
    public void forEachSection(ChunkRenderer.LodSectionVisitor visitor) {
        for (long key : meshes.keySet()) {
            SectionPos pos = SectionPos.fromLong(key);
            visitor.visit(pos.level(), pos.x(), pos.y(), pos.z());
        }
    }

    /** The number of resident coarse meshes, for diagnostics. */
    public int residentSections() {
        return meshes.size();
    }

    /**
     * Whether a section has reached its final appearance — an uploaded mesh, or a build
     * that finished with nothing to draw. One that is queued or mid-build is <em>not</em>
     * renderable, and a coarser section must keep covering its volume until it is. Render
     * thread.
     */
    public boolean isSectionRenderable(long sectionKey) {
        return meshes.containsKey(sectionKey) || resolvedEmpty.contains(sectionKey);
    }

    private void retire(ArenaMesh mesh) {
        retired.addLast(new Retired(mesh, frameCounter + RETIREMENT_DELAY_FRAMES));
    }

    private MeshData toMeshData(LodSectionMesher.Result r) {
        ByteBuffer vertexBytes = ByteBuffer
                .allocateDirect(r.vertexCount() * VertexLayout.STRIDE_BYTES)
                .order(ByteOrder.nativeOrder());
        vertexBytes.asFloatBuffer().put(r.vertices(), 0, r.vertexCount() * VertexLayout.FLOATS_PER_VERTEX);

        ByteBuffer indexBytes = ByteBuffer
                .allocateDirect(r.indices().length * Integer.BYTES)
                .order(ByteOrder.nativeOrder());
        indexBytes.asIntBuffer().put(r.indices());

        return new MeshData(vertexBytes, indexBytes, r.vertexCount(), r.indices().length);
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    /** Stops the worker and disposes every resident and retired mesh. Render thread. */
    public void dispose() {
        running.set(false);
        if (worker != null) {
            worker.interrupt();
        }
        engine.waitIdle();
        for (ArenaMesh mesh : meshes.values()) {
            mesh.dispose();
        }
        meshes.clear();
        tracked.clear();
        arrived.clear();
        resolvedEmpty.clear();
        for (Retired r : retired) {
            r.mesh.dispose();
        }
        retired.clear();
    }

    // ===============================================================
    // Inner Types
    // ===============================================================

    /**
     * A queued piece of coarse-section work — asking for one, or meshing one — ordered
     * nearest-first, with a monotonic tiebreaker for stable ordering.
     */
    private record BuildTask(long key, double priority, long seq) implements Comparable<BuildTask> {
        @Override
        public int compareTo(BuildTask other) {
            int c = Double.compare(priority, other.priority);
            return c != 0 ? c : Long.compare(seq, other.seq);
        }
    }

    private record BuildResult(long key, LodSectionMesher.Result result) {
    }

    private record Retired(ArenaMesh mesh, long disposeAtFrame) {
    }
}
