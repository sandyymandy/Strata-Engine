package engine.strata.client.render.chunk;

import engine.strata.client.render.Camera;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.chunk.ChunkManager;
import engine.strata.common.world.chunk.ChunkPos;
import engine.strata.common.world.chunk.Region;
import engine.strata.common.world.chunk.SectionPos;
import engine.strata.client.render.lod.LodManager;
import engine.strata.client.render.lod.NodeStore;
import engine.strata.client.render.mesh.ChunkMeshBuilder;
import engine.strata.client.render.mesh.ChunkMeshData;
import engine.strata.client.render.mesh.MeshLosses;
import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.helios.rendering.rendering.frame.DrawList;
import engine.helios.rendering.rendering.mesh.ArenaMesh;
import org.apache.logging.log4j.Logger;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

// ===============================================================
// ChunkRenderer
// ===============================================================

/**
 * Uploads finished chunk meshes to the GPU and submits the visible set to the
 * frame {@link DrawList}.
 *
 * <p>Every mesh goes into one shared geometry arena and the whole visible set is
 * submitted to the batched channel, so a chunk costs one indirect command record
 * rather than a buffer bind and a draw, and per-frame CPU cost does not scale with
 * the visible chunk count.
 *
 * <p>Because the arena is drawn with a single shared identity transform, vertices
 * are baked into world space at upload time — see
 * {@link ChunkMeshData#toWorldMeshData(float, float, float)} — instead of carrying
 * a per-chunk model matrix.
 */
public final class ChunkRenderer {

    private static final Logger LOG = CoreLogger.get(ChunkRenderer.class);

    /**
     * Upload ceiling per frame. All of a frame's uploads share one arena transfer
     * and one fence wait, so the per-chunk sync cost that once bounded this at a
     * handful is amortised away and it can be large.
     */
    private static final int MAX_UPLOADS_PER_FRAME = 48;

    /**
     * Consecutive frames a chunk must read back confirmed-hidden before its mesh is
     * evicted. Any visible reading resets the streak, so one borderline sample — a
     * corner grazing the Hi-Z pyramid's mip approximation — cannot evict a chunk the
     * player is about to see.
     */
    private static final int OCCLUSION_EVICTION_FRAMES = 120;

    /** Frames to wait before destroying a retired mesh; at least the frames in flight. */
    private static final int RETIREMENT_DELAY_FRAMES = 4;

    /**
     * Frames between sweeps for chunks that have data and no mesh. Two seconds at
     * sixty: long enough that a chunk still legitimately queued is not counted.
     */
    private static final int REPAIR_INTERVAL_FRAMES = 120;

    private static final long DRAW_REPORT_INTERVAL_NANOS = 3_000_000_000L;

    /**
     * Chunks per axis in a level-1 LOD section — the granularity at which a volume is
     * promoted from coarse LOD to full detail. Promotion is all-or-nothing across the
     * eight chunks it covers.
     */
    private static final int PROMOTION_SPAN = 2;

    /**
     * How long a section may stay incomplete before it is promoted anyway.
     *
     * <p>Wall time, not frames: this renderer runs at anything from 60 to 600 frames a
     * second, so a frame count is a different amount of patience on every machine.
     *
     * <p>Fifteen seconds, because it has to cover the worst case rather than the usual
     * one — descending from a height retires the entire full-detail volume, and
     * refilling four thousand chunks at the send budget takes most of ten.
     */
    private static final long PROMOTION_PATIENCE_NANOS = 15_000_000_000L;

    /**
     * Arena occupancy before occlusion-hidden chunks are actually evicted. Residency
     * gating exists to relieve arena pressure; with headroom to spare, evicting a
     * provably-invisible chunk only churns it back through the mesh queue.
     */
    private static final float ARENA_PRESSURE_EVICT_THRESHOLD = 0.80f;

    private final ChunkManager chunkManager;
    private final ChunkMeshBuilder meshBuilder;
    private final HeliosRenderEngine engine;
    private final Camera camera;

    /** The mesher's skip-list, taken rather than created: one of the two has to own it. */
    private final ChunkOcclusionState occlusion;

    /**
     * Uploaded arena handles keyed by packed chunk coordinate rather than
     * {@link ChunkPos}, so the per-frame submit loop allocates and hashes nothing.
     */
    private final Map<Long, ArenaMesh> meshes = new HashMap<>();

    /**
     * Uploaded this frame and not drawable until the next.
     *
     * <p>The transfer filling these is submitted without a wait, so the geometry is not
     * on the GPU while the frame that queued it draws. The chunk keeps showing whatever
     * it had for one more frame, which is invisible; waiting for the copy cost several
     * milliseconds of every streaming frame, which was not.
     */
    private final Map<Long, ArenaMesh> pending = new HashMap<>();

    /**
     * Finished meshes an upload refused, retried later.
     *
     * <p>Kept rather than dropped: nothing re-meshes a chunk that has not changed, so a
     * dropped refusal is terrain the client holds, collides with, and never draws.
     */
    private final ArrayDeque<ChunkMeshData> refusedUploads = new ArrayDeque<>();

    /**
     * Chunks whose most recent mesh was empty — blocks but no visible faces, common
     * underground. They correctly have no arena mesh, so they must not be counted as
     * holes in the diagnostics.
     */
    private final Set<Long> meshedEmpty = new HashSet<>();

    /**
     * The GPU LOD traversal's node mirror, populated as a flat set of level-0 nodes,
     * one per resident chunk mesh. Allocated on the first frame LOD is found active.
     */
    private NodeStore lodStore;

    /** Resident chunk key to level-0 node id, kept in step with {@link #meshes}. */
    private final Map<Long, Integer> lodNodes = new HashMap<>();

    /** Reused seed scratch, so the per-frame push allocates nothing. */
    private int[] lodSeed = new int[1024];

    private LodManager lodManager;

    /**
     * Meshes awaiting disposal with the frame at which it is safe. A mesh replaced this
     * frame may still be referenced by command buffers already submitted.
     */
    private final ArrayDeque<Retired> retired = new ArrayDeque<>();

    private long frameCounter = 0;
    private int framesSinceRepair;
    private int meshRepairs;
    private long lastDrawReportNanos;

    /** Reused scratch for a chunk's local mesh bounds. */
    private final float[] boundsScratch = new float[6];

    private int chunksRendered = 0;
    private int chunksCulled = 0;
    private int lodCulledOverChunks = 0;
    private int chunksHeldForPromotion = 0;
    private int forcedPromotions;

    /** Per-frame memo of {@link #fullDetailReady}, so the eight-chunk test runs once. */
    private final Map<Long, Boolean> promotionReady = new HashMap<>();

    /**
     * When each incomplete promotion section was first seen incomplete.
     *
     * <p>The gate withholds all eight chunks until every one is renderable, which
     * assumes every one is coming. The server decides what to send from its own idea of
     * where the player is, so a section straddling a disagreement contains a chunk that
     * will never arrive — and waiting costs the seven that did, permanently.
     */
    private final Map<Long, Long> incompleteSince = new HashMap<>();

    /**
     * Sections promoted despite never completing, held so the decision is stable.
     * Without it the section reverts to incomplete next frame and the terrain flickers
     * between drawn and coarse for as long as the missing chunk stays missing.
     */
    private final Set<Long> forcedSections = new HashSet<>();

    /** Per-frame memo of {@link #supersededByFinerDetail}. */
    private final Map<Long, Boolean> sectionSuperseded = new HashMap<>();

    // ===============================================================
    // Construction
    // ===============================================================

    public ChunkRenderer(ChunkManager chunkManager, ChunkMeshBuilder meshBuilder,
                         HeliosRenderEngine engine, Camera camera) {
        this.chunkManager = chunkManager;
        this.meshBuilder = meshBuilder;
        this.engine = engine;
        this.camera = camera;
        this.occlusion = meshBuilder.occlusion();
    }

    // ===============================================================
    // Per-frame upload
    // ===============================================================

    /**
     * Advances the frame counter and destroys retired meshes whose in-flight window has
     * passed. Once per frame from the pre-frame phase, before new uploads. Render thread.
     */
    public void beginFrame() {
        frameCounter++;
        while (!retired.isEmpty() && retired.peekFirst().disposeAtFrame <= frameCounter) {
            retired.pollFirst().mesh.dispose();
        }
        publishUploaded();
        repairMissingMeshes();
    }

    /**
     * Makes the previous frame's uploads drawable. Safe here and not earlier: the
     * staging ring waits on the submission that filled them at the start of the frame.
     */
    private void publishUploaded() {
        if (pending.isEmpty()) {
            return;
        }
        for (Map.Entry<Long, ArenaMesh> entry : pending.entrySet()) {
            ArenaMesh previous = meshes.put(entry.getKey(), entry.getValue());
            if (previous != null) {
                retire(previous);
            }
        }
        pending.clear();
    }

    /**
     * Uploads finished CPU meshes into the geometry arena, retiring whatever they
     * replace. Render thread, outside the frame's record/submit window.
     */
    public void processUploads() {
        for (int i = 0; i < MAX_UPLOADS_PER_FRAME; i++) {
            /*
             * Retries first: they are older than anything the builder has waiting, and
             * leaving them behind new work is how one refusal becomes a permanent hole.
             */
            ChunkMeshData data = refusedUploads.pollFirst();
            if (data == null) {
                data = meshBuilder.pollUpload();
            }
            if (data == null) {
                break;
            }
            if (isUnloaded(packKey(data.pos()))) {
                continue;
            }

            long key = packKey(data.pos());

            if (data.isEmpty()) {
                ArenaMesh previous = meshes.remove(key);
                if (previous != null) {
                    retire(previous);
                }
                ArenaMesh notYetShown = pending.remove(key);
                if (notYetShown != null) {
                    retire(notYetShown);
                }
                meshedEmpty.add(key);
                continue;
            }
            meshedEmpty.remove(key);

            float originX = data.pos().x() * (float) Chunk.SIZE;
            float originY = data.pos().y() * (float) Chunk.SIZE;
            float originZ = data.pos().z() * (float) Chunk.SIZE;

            /*
             * The mesh's actual vertex extent, not the full chunk cube. It still contains
             * every rendered vertex, so occlusion stays conservative, but a thin shell of
             * surface terrain culls far more of what is genuinely hidden.
             */
            float[] b = boundsScratch;
            data.computeLocalBounds(b);
            ArenaMesh mesh = engine.uploadChunkGeometry(
                    data.toWorldMeshData(originX, originY, originZ),
                    originX + b[0], originY + b[1], originZ + b[2],
                    originX + b[3], originY + b[4], originZ + b[5]);

            if (mesh != null) {
                /*
                 * Queued rather than swapped in, so a failed upload leaves the last good
                 * geometry on screen instead of making a chunk blink out on a block edit.
                 */
                ArenaMesh superseded = pending.put(key, mesh);
                if (superseded != null) {
                    retire(superseded);
                }
            } else {
                /*
                 * Out of room in the arena or this frame's staging slot. Everything after
                 * it would be refused too, and each attempt costs an arena allocation that
                 * is immediately handed back.
                 */
                refusedUploads.addFirst(data);
                break;
            }
        }

        engine.flushChunkUploads();
    }

    /**
     * Retires meshes whose chunks are no longer loaded, deferring disposal past the
     * in-flight window.
     *
     * <p>Occlusion entries are dropped here rather than alongside the meshes below,
     * because a chunk evicted for occlusion has no mesh left to walk — it would be
     * exactly the entry that outlived its chunk.
     */
    public void pruneOrphans() {
        Iterator<Map.Entry<Long, ArenaMesh>> it = meshes.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, ArenaMesh> entry = it.next();
            if (isUnloaded(entry.getKey())) {
                retire(entry.getValue());
                it.remove();
            }
        }
        Iterator<Map.Entry<Long, ArenaMesh>> pendingIt = pending.entrySet().iterator();
        while (pendingIt.hasNext()) {
            Map.Entry<Long, ArenaMesh> entry = pendingIt.next();
            if (isUnloaded(entry.getKey())) {
                retire(entry.getValue());
                pendingIt.remove();
            }
        }
        meshedEmpty.removeIf(this::isUnloaded);
        incompleteSince.keySet().removeIf(key -> !promotionReady.containsKey(key));
        forcedSections.removeIf(key -> !promotionReady.containsKey(key));
        occlusion.forgetIf(this::isUnloaded);
    }

    private boolean isUnloaded(long key) {
        return chunkManager.getChunk(
                ChunkPos.unpackX(key), ChunkPos.unpackY(key), ChunkPos.unpackZ(key)) == null;
    }

    private void retire(ArenaMesh mesh) {
        retired.addLast(new Retired(mesh, frameCounter + RETIREMENT_DELAY_FRAMES));
    }

    // ===============================================================
    // Submission
    // ===============================================================

    /**
     * Submits visible chunk meshes to the batched arena channel, culling in two phases:
     * whole regions by distance, then each surviving chunk against the camera frustum.
     *
     * @param draws the frame draw list to populate.
     */
    public void submit(DrawList draws) {
        if (engine.isLodActive()) {
            /*
             * LOD owns the geometry pass: the GPU traversal culls and draws from the
             * shared arena in-frame, so draw-list submission is skipped.
             */
            prepareLod();
            return;
        }

        chunksRendered = 0;
        chunksCulled = 0;
        lodCulledOverChunks = 0;
        chunksHeldForPromotion = 0;
        promotionReady.clear();
        sectionSuperseded.clear();

        Vec3d camPos = camera.getCullPos();
        float camX = (float) camPos.getX();
        float camY = (float) camPos.getY();
        float camZ = (float) camPos.getZ();

        /* Loaded horizontal radius plus a region of margin, so edge regions do not pop. */
        float maxDistance = chunkManager.horizontalRenderDistance() * (float) Chunk.SIZE
                + Region.BLOCK_SIZE;

        /*
         * Residency eviction needs both: the cull freeze off, because the occlusion
         * readback stops advancing while frozen and evicting against a frozen snapshot
         * would disturb the state being inspected; and real arena pressure, because
         * with headroom there is nothing to relieve. Streaks are tracked either way, so
         * crossing the threshold reclaims the already-hidden set promptly.
         */
        boolean gateResidency = !camera.isCullFrozen();
        boolean underPressure = engine.chunkArenaPressure() >= ARENA_PRESSURE_EVICT_THRESHOLD;

        /*
         * The promotion gate may only withhold a chunk while coarse LOD covers it. With
         * LOD inactive the loaded volume is an ellipsoid, so sections straddle its edge
         * and some of their chunks never load — a gate would carve permanent holes.
         */
        boolean promotionGate = lodManager != null && lodManager.isActive();

        for (Region region : chunkManager.getVisibleRegions(camX, camY, camZ, maxDistance)) {
            for (Chunk chunk : region.getChunks()) {
                long key = packKey(chunk.getChunkX(), chunk.getChunkY(), chunk.getChunkZ());

                float minX = chunk.getChunkX() * (float) Chunk.SIZE;
                float minY = chunk.getChunkY() * (float) Chunk.SIZE;
                float minZ = chunk.getChunkZ() * (float) Chunk.SIZE;

                boolean inFrustum = camera.isAabbVisible(minX, minY, minZ,
                        minX + Chunk.SIZE, minY + Chunk.SIZE, minZ + Chunk.SIZE);

                ArenaMesh mesh = meshes.get(key);
                if (mesh == null) {
                    /* Evicted for occlusion and back in view: a render candidate again. */
                    if (inFrustum && occlusion.isHidden(key)) {
                        occlusion.clearEvicted(key);
                        meshBuilder.requestMesh(
                                new ChunkPos(chunk.getChunkX(), chunk.getChunkY(), chunk.getChunkZ()));
                    }
                    continue;
                }

                if (!inFrustum) {
                    chunksCulled++;
                    continue;
                }

                if (gateResidency) {
                    if (engine.isChunkSlotVisible(mesh.slotId())) {
                        occlusion.recordVisible(key);
                    } else {
                        int hidden = occlusion.recordHidden(key);
                        if (underPressure && hidden >= OCCLUSION_EVICTION_FRAMES) {
                            meshes.remove(key);
                            retire(mesh);
                            occlusion.markEvicted(key);
                            chunksCulled++;
                            continue;
                        }
                    }
                }

                /*
                 * Only drawn once every chunk in its level-1 section is renderable. Until
                 * then the coarse section still covers this volume and drawing both would
                 * overlap. A volume flips from coarse to full detail in one step, but its
                 * chunks need time to generate and mesh, so the coarse section must hold.
                 */
                if (promotionGate && !fullDetailReady(promotionKey(chunk.getChunkX(),
                        chunk.getChunkY(), chunk.getChunkZ()))) {
                    chunksHeldForPromotion++;
                    continue;
                }

                draws.drawBatched(mesh);
                chunksRendered++;
            }
        }

        submitLod(draws);
        reportDrawing();
    }

    /**
     * Reports what became of the chunks this client holds.
     *
     * <p>Read together the counts say which side is at fault: chunks withheld while the
     * client holds their whole section means the gate; chunks drawn while the view is
     * coarse means the draw list; both near zero with terrain missing means the geometry
     * never existed.
     */
    private void reportDrawing() {
        long now = System.nanoTime();
        if (now - lastDrawReportNanos < DRAW_REPORT_INTERVAL_NANOS) {
            return;
        }
        lastDrawReportNanos = now;

        int meshless = 0;
        for (Chunk chunk : chunkManager.getAllChunks()) {
            if (!chunk.isGenerated()) {
                continue;
            }
            long key = packKey(chunk.getChunkX(), chunk.getChunkY(), chunk.getChunkZ());
            if (meshes.containsKey(key) || meshedEmpty.contains(key)) {
                continue;
            }
            meshless++;
        }

        LOG.info("Drawing: {} chunk(s) held, {} mesh(es) resident, {} chunk(s) with data "
                        + "and no mesh, {} drawn, {} culled, {} held for promotion, "
                        + "{} coarse section(s) suppressed, {} forced, {} repaired",
                chunkManager.getTotalChunks(), meshes.size(), meshless, chunksRendered,
                chunksCulled, chunksHeldForPromotion, lodCulledOverChunks, forcedPromotions,
                meshRepairs);
    }

    /**
     * Submits coarse LOD terrain into the same batched channel as chunks, unless the
     * next finer representation has completely superseded it. Every level extends inward
     * past its own shell so it can act as a placeholder while finer geometry builds,
     * which is what removes the holes that used to appear at every level boundary.
     */
    private void submitLod(DrawList draws) {
        if (lodManager == null || !lodManager.isActive()) {
            return;
        }
        float[] b = boundsScratch;
        lodManager.forEachMeshEntry((sectionKey, mesh) -> {
            if (supersededByFinerDetail(sectionKey)) {
                lodCulledOverChunks++;
                return;
            }
            mesh.worldBounds(b);
            if (camera.isAabbVisible(b[0], b[1], b[2], b[3], b[4], b[5])) {
                draws.drawBatched(mesh);
                chunksRendered++;
            } else {
                chunksCulled++;
            }
        });
    }

    /**
     * Whether finer geometry now covers a coarse section completely, in which case it
     * must not be drawn.
     *
     * <p>Promotion always replaces one section with eight finer ones, so this single
     * rule keeps every level boundary exact: the coarse section keeps drawing until all
     * eight replacements are ready and stops the moment they are. Neither a hole nor an
     * overlap is representable.
     */
    private boolean supersededByFinerDetail(long sectionKey) {
        Boolean memo = sectionSuperseded.get(sectionKey);
        if (memo != null) {
            return memo;
        }
        SectionPos pos = SectionPos.fromLong(sectionKey);
        boolean superseded;
        if (pos.level() <= 1) {
            /*
             * Genuine completeness only. A section promoted because it timed out is not
             * one whose chunks cover the volume, and suppressing its coarse terrain on
             * that basis removes the only thing drawing it.
             */
            superseded = promotionComplete(packKey(pos.x(), pos.y(), pos.z()));
        } else {
            superseded = true;
            int childLevel = pos.level() - 1;
            for (int dx = 0; dx < 2 && superseded; dx++) {
                for (int dy = 0; dy < 2 && superseded; dy++) {
                    for (int dz = 0; dz < 2 && superseded; dz++) {
                        long child = SectionPos.pack(childLevel,
                                pos.x() * 2 + dx, pos.y() * 2 + dy, pos.z() * 2 + dz);
                        superseded = lodManager.isSectionRenderable(child);
                    }
                }
            }
        }
        sectionSuperseded.put(sectionKey, superseded);
        return superseded;
    }

    /** The level-1 section a chunk belongs to, packed with the chunk key scheme. */
    private static long promotionKey(int chunkX, int chunkY, int chunkZ) {
        return packKey(Math.floorDiv(chunkX, PROMOTION_SPAN),
                Math.floorDiv(chunkY, PROMOTION_SPAN),
                Math.floorDiv(chunkZ, PROMOTION_SPAN));
    }

    /**
     * Whether a promotion section's chunks may draw.
     *
     * <p>This predicate and {@link #supersededByFinerDetail} are exact complements:
     * when it holds the eight chunks draw and the coarse section is suppressed, and
     * when it does not the coarse section draws and the chunks are withheld. There is
     * never a moment where neither covers the volume or both do.
     */
    private boolean fullDetailReady(long promotionKey) {
        if (promotionComplete(promotionKey)) {
            return true;
        }
        return forcedSections.contains(promotionKey);
    }

    /**
     * Whether every chunk of a section is genuinely renderable, memoized for the frame.
     *
     * <p>Separate from {@link #fullDetailReady} because the two differ once a section
     * has been force-promoted, and only one of them may suppress the coarse terrain.
     */
    private boolean promotionComplete(long promotionKey) {
        Boolean memo = promotionReady.get(promotionKey);
        if (memo != null) {
            return memo;
        }
        int baseX = ChunkPos.unpackX(promotionKey) * PROMOTION_SPAN;
        int baseY = ChunkPos.unpackY(promotionKey) * PROMOTION_SPAN;
        int baseZ = ChunkPos.unpackZ(promotionKey) * PROMOTION_SPAN;
        boolean ready = true;
        for (int dx = 0; dx < PROMOTION_SPAN && ready; dx++) {
            for (int dy = 0; dy < PROMOTION_SPAN && ready; dy++) {
                for (int dz = 0; dz < PROMOTION_SPAN && ready; dz++) {
                    ready = chunkRenderable(baseX + dx, baseY + dy, baseZ + dz);
                }
            }
        }

        if (ready) {
            incompleteSince.remove(promotionKey);
            forcedSections.remove(promotionKey);
        } else if (forcedSections.contains(promotionKey)) {
            /* Already given up waiting; the answer stays incomplete so coarse keeps covering. */
            incompleteSince.remove(promotionKey);
        } else if (!expectedInFullDetail(baseX, baseY, baseZ)) {
            /*
             * Beyond the full-detail radius these are the LOD rings' own sections, their
             * chunks are not meant to be resident, and promoting one would suppress the
             * coarse section that is the only thing drawing that volume.
             */
            incompleteSince.remove(promotionKey);
        } else {
            long now = System.nanoTime();
            long since = incompleteSince.computeIfAbsent(promotionKey, key -> now);
            if (now - since >= PROMOTION_PATIENCE_NANOS) {
                /* Whatever is missing is not in flight; draw the seven that arrived. */
                forcedSections.add(promotionKey);
                forcedPromotions++;
                LOG.warn("Section [{}, {}, {}] never completed in {}s; drawing the chunks "
                                + "that arrived ({} so far)",
                        ChunkPos.unpackX(promotionKey), ChunkPos.unpackY(promotionKey),
                        ChunkPos.unpackZ(promotionKey),
                        PROMOTION_PATIENCE_NANOS / 1_000_000_000L, forcedPromotions);
            }
        }

        promotionReady.put(promotionKey, ready);
        return ready;
    }

    /**
     * Whether a section sits inside the volume the client keeps at full detail, measured
     * against the camera. A section outside it belongs to the LOD rings and is
     * incomplete by design, so the patience above must never see it.
     */
    private boolean expectedInFullDetail(int baseX, int baseY, int baseZ) {
        Vec3d camera = this.camera.getCullPos();
        for (int dx = 0; dx < PROMOTION_SPAN; dx++) {
            for (int dy = 0; dy < PROMOTION_SPAN; dy++) {
                for (int dz = 0; dz < PROMOTION_SPAN; dz++) {
                    if (!chunkManager.isWithinRenderVolumeOf(baseX + dx, baseY + dy,
                            baseZ + dz, camera.getX(), camera.getY(), camera.getZ())) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Whether a chunk contributes its final appearance: it has a mesh, it meshed to
     * nothing, or it generated to pure air. Anything else must keep the coarse section
     * in place.
     */
    private boolean chunkRenderable(int chunkX, int chunkY, int chunkZ) {
        long key = packKey(chunkX, chunkY, chunkZ);
        if (meshes.containsKey(key) || meshedEmpty.contains(key)) {
            return true;
        }
        /*
         * A chunk evicted for occlusion counts as settled: it has no mesh on purpose.
         * Treating it as not-ready withheld the seven visible chunks sharing its section
         * because of one nobody can see. It regains a mesh the moment it comes back in view.
         */
        if (occlusion.isHidden(key)) {
            return true;
        }
        /* Pure-air chunks are a key with no Chunk object and are never meshed. */
        return chunkManager.isChunkLoaded(chunkX, chunkY, chunkZ)
                && chunkManager.getChunk(chunkX, chunkY, chunkZ) == null;
    }

    /**
     * Re-requests meshes for chunks the client holds but has never drawn.
     *
     * <p>A safety net rather than a mechanism. Every route from "the client has this
     * chunk" to "a mesh exists" is meant to be complete, and each one that has turned
     * out not to be presented identically: terrain that collides, never draws, and never
     * recovers, taking its promotion section with it.
     *
     * <p>It runs rarely and only on chunks resident long enough that a pool of six
     * meshers would have finished them, so it cannot mask a slow path as a working one.
     * A repair that keeps happening is a defect not yet found, which is why it logs.
     */
    private void repairMissingMeshes() {
        if (++framesSinceRepair < REPAIR_INTERVAL_FRAMES) {
            return;
        }
        framesSinceRepair = 0;

        int repaired = 0;
        for (Chunk chunk : chunkManager.getAllChunks()) {
            if (!chunk.isGenerated() || chunk.isReleased()) {
                continue;
            }
            long key = packKey(chunk.getChunkX(), chunk.getChunkY(), chunk.getChunkZ());
            if (meshes.containsKey(key) || pending.containsKey(key)
                    || meshedEmpty.contains(key) || occlusion.isHidden(key)) {
                continue;
            }
            ChunkPos pos = new ChunkPos(
                    chunk.getChunkX(), chunk.getChunkY(), chunk.getChunkZ());
            /* Already in line is not stuck; without this the sweep re-requests the backlog. */
            if (meshBuilder.isQueued(pos)) {
                continue;
            }
            meshBuilder.requestMesh(pos);
            repaired++;
        }

        if (repaired > 0) {
            meshRepairs += repaired;
            LOG.warn("Re-requested {} chunk(s) the client holds but has never drawn "
                    + "({} since start); mesh requests lost: {}",
                    repaired, meshRepairs, MeshLosses.summary());
        }
    }

    public void setLodManager(LodManager lodManager) {
        this.lodManager = lodManager;
    }

    // ===============================================================
    // LOD node tree
    // ===============================================================

    /**
     * Reconciles the level-0 node set with the resident meshes and pushes this frame's
     * node mirror, draw params and frontier seed to the backend. Render thread, before
     * the frame records its geometry pass.
     *
     * <p>Each resident chunk becomes a level-0 leaf whose geometry id is its arena slot.
     * The seed is the whole node set, since flat leaves have no children to descend into.
     */
    private void prepareLod() {
        if (lodStore == null) {
            lodStore = new NodeStore(4096);
        }

        Iterator<Map.Entry<Long, Integer>> it = lodNodes.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Integer> entry = it.next();
            if (!meshes.containsKey(entry.getKey())) {
                lodStore.freeRun(entry.getValue(), 1);
                it.remove();
            }
        }

        int seedCount = 0;
        for (Map.Entry<Long, ArenaMesh> entry : meshes.entrySet()) {
            long key = entry.getKey();
            ArenaMesh mesh = entry.getValue();

            Integer nodeId = lodNodes.get(key);
            if (nodeId == null) {
                nodeId = lodStore.allocate();
                lodStore.setSection(nodeId,
                        SectionPos.ofChunk(ChunkPos.unpackX(key), ChunkPos.unpackY(key),
                                ChunkPos.unpackZ(key)));
                lodNodes.put(key, nodeId);
            }
            lodStore.setGeometry(nodeId, mesh.slotId());
            engine.setLodDrawParams(mesh.slotId(), mesh.indexCount(),
                    mesh.firstIndex(), mesh.vertexOffset());

            if (seedCount >= lodSeed.length) {
                lodSeed = Arrays.copyOf(lodSeed, lodSeed.length * 2);
            }
            lodSeed[seedCount++] = nodeId;
        }

        engine.syncLodNodes(lodStore.gpuMirror(), lodStore.highWater());
        engine.seedLodTraversal(lodSeed, seedCount);
        chunksRendered = seedCount;
    }

    /** Receives each live LOD node's detail level and section coordinate. */
    public interface LodSectionVisitor {
        void visit(int level, int x, int y, int z);
    }

    /** Receives each resident coarse section's packed key and arena mesh. */
    public interface LodMeshVisitor {
        void visit(long sectionKey, ArenaMesh mesh);
    }

    /**
     * Visits every live LOD node's section. Render thread only, so no snapshot is
     * needed. A no-op until the LOD path has run at least once.
     */
    public void forEachLodSection(LodSectionVisitor visitor) {
        if (lodManager != null && lodManager.isActive()) {
            lodManager.forEachSection(visitor);
            return;
        }
        if (lodStore == null) {
            return;
        }
        for (int nodeId : lodNodes.values()) {
            SectionPos pos = lodStore.section(nodeId);
            visitor.visit(pos.level(), pos.x(), pos.y(), pos.z());
        }
    }

    // ===============================================================
    // Lifecycle and stats
    // ===============================================================

    public int chunksRendered() {
        return chunksRendered;
    }

    public int chunksCulled() {
        return chunksCulled;
    }

    public int lodCulledOverChunks() {
        return lodCulledOverChunks;
    }

    public int chunksHeldForPromotion() {
        return chunksHeldForPromotion;
    }

    public int uploadedMeshCount() {
        return meshes.size();
    }

    /** Disposes every uploaded and retired mesh. Shutdown, render thread only. */
    public void dispose() {
        engine.waitIdle();
        for (ArenaMesh mesh : meshes.values()) {
            mesh.dispose();
        }
        meshes.clear();
        for (ArenaMesh mesh : pending.values()) {
            mesh.dispose();
        }
        pending.clear();
        for (Retired r : retired) {
            r.mesh.dispose();
        }
        retired.clear();
        meshedEmpty.clear();
        lodNodes.clear();
        lodStore = null;
        LOG.info("Released all chunk meshes");
    }

    // ===============================================================
    // Key packing
    // ===============================================================

    /*
     * The same 21-bit-per-axis packed coordinate the chunk manager uses, so the render
     * cache and the world cache share one addressing scheme.
     */

    private static long packKey(ChunkPos pos) {
        return pos.packed();
    }

    private static long packKey(int chunkX, int chunkY, int chunkZ) {
        return ChunkPos.pack(chunkX, chunkY, chunkZ);
    }

    // ===============================================================
    // Inner types
    // ===============================================================

    /**
     * A mesh awaiting disposal once every frame that could reference it has completed.
     * Deferring the free is what stops a reused arena slot being overwritten while an
     * already-submitted frame still draws the old geometry.
     */
    private record Retired(ArenaMesh mesh, long disposeAtFrame) {
    }
}
