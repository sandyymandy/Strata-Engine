package engine.strata.core.world.render;

import engine.strata.core.client.frontend.render.Camera;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.util.Vec3d;
import engine.strata.core.world.chunk.Chunk;
import engine.strata.core.world.chunk.ChunkManager;
import engine.strata.core.world.chunk.ChunkPos;
import engine.strata.core.world.chunk.Region;
import engine.strata.core.world.mesh.ChunkMeshBuilder;
import engine.strata.core.world.mesh.ChunkMeshData;
import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.helios.rendering.rendering.frame.DrawList;
import engine.helios.rendering.rendering.mesh.ArenaMesh;
import org.apache.logging.log4j.Logger;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

// ===============================================================
// ChunkRenderer
// ===============================================================

/**
 * Bridges the chunk world to the Helios deferred pipeline: it uploads finished
 * chunk meshes to the GPU and submits the visible set to the frame
 * {@link DrawList}.
 *
 * <p>Draw-call minimization (Phase 2a): every chunk mesh is uploaded into one
 * shared Helios geometry arena rather than its own buffers, and the whole visible
 * set is submitted to the frame's batched channel so Helios draws it with a single
 * indexed indirect call. A chunk therefore costs one indirect command record, not
 * a buffer bind and a draw, and per-frame CPU cost no longer scales with the
 * visible chunk count. Fully-occluded interior faces were already removed by the
 * mesher; meshes are uploaded a bounded number per frame and pruned when their
 * chunk unloads so arena memory tracks the loaded set.
 *
 * <p>Because the arena is drawn with one shared identity transform, chunk vertices
 * are baked into world space at upload time (see
 * {@link ChunkMeshData#toWorldMeshData(float, float, float)}) instead of carrying
 * a per-chunk model matrix.
 */
public final class ChunkRenderer {

    private static final Logger LOG = CoreLogger.get(ChunkRenderer.class);

    /**
     * Upper bound on mesh uploads processed per frame. All of a frame's uploads
     * are batched into one arena transfer with a single fence wait (see
     * {@link HeliosRenderEngine#flushChunkUploads()}), so the per-chunk sync cost
     * that used to bound this at a handful is amortised away and this can be large
     * &mdash; the streaming backlog drains far faster and chunks appear sooner.
     */
    private static final int MAX_UPLOADS_PER_FRAME = 48;

    private final ChunkManager chunkManager;
    private final ChunkMeshBuilder meshBuilder;
    private final HeliosRenderEngine engine;
    private final Camera camera;

    /**
     * Uploaded chunk arena handles keyed by a packed 64-bit chunk coordinate
     * rather than a {@link ChunkPos} object. The submit path runs every frame over
     * the whole visible set; keying by a primitive {@code long} keeps that hot loop
     * free of the per-chunk {@code ChunkPos} allocation and hashing.
     */
    private final Map<Long, ArenaMesh> meshes = new HashMap<>();

    /**
     * Keys of chunks whose most recent mesh was <em>empty</em> &mdash; i.e. they
     * have blocks but no visible faces (a fully-solid, fully-enclosed chunk, common
     * underground). These correctly have no arena mesh and are invisible, so they
     * must not be miscounted as holes in the diagnostics.
     */
    private final java.util.Set<Long> meshedEmpty = new java.util.HashSet<>();

    /**
     * Meshes awaiting disposal, each paired with the frame count at which it is
     * safe to destroy. A mesh replaced or orphaned this frame may still be
     * referenced by command buffers for frames already submitted, so its buffers
     * are destroyed only after enough frames have elapsed for those to complete.
     */
    private final java.util.ArrayDeque<Retired> retired = new java.util.ArrayDeque<>();

    /**
     * Frames to wait before destroying a retired mesh. Must be at least the
     * number of frames in flight; a small margin is used for safety.
     */
    private static final int RETIREMENT_DELAY_FRAMES = 4;

    private long frameCounter = 0;

    private int chunksRendered = 0;
    private int chunksCulled = 0;

    // ── Diagnostics ───────────────────────────────────────────────────────────

    /**
     * Chunks that are generated and non-empty and sit in a visible region but have
     * no uploaded mesh &mdash; i.e. actual holes. Recomputed each {@link #submit}.
     */
    private int chunksMissingMesh = 0;

    /** Arena-full upload failures observed since the last diagnostic log. */
    private int uploadFailuresSinceLog = 0;

    /** Successful uploads since the last diagnostic log. */
    private int uploadsSinceLog = 0;

    /** Log the diagnostic summary roughly this many frames apart. */
    private static final long DIAG_LOG_INTERVAL_FRAMES = 240;

    // ===============================================================
    // Construction
    // ===============================================================

    public ChunkRenderer(ChunkManager chunkManager, ChunkMeshBuilder meshBuilder,
                         HeliosRenderEngine engine, Camera camera) {
        this.chunkManager = chunkManager;
        this.meshBuilder = meshBuilder;
        this.engine = engine;
        this.camera = camera;
    }

    // ===============================================================
    // Per-Frame Upload
    // ===============================================================

    /**
     * Advances the frame counter and destroys any retired meshes whose in-flight
     * window has passed. Call once per frame from the pre-frame phase, before new
     * uploads. Runs on the render thread.
     */
    public void beginFrame() {
        frameCounter++;
        while (!retired.isEmpty() && retired.peekFirst().disposeAtFrame <= frameCounter) {
            retired.pollFirst().mesh.dispose();
        }

        if (frameCounter % DIAG_LOG_INTERVAL_FRAMES == 0) {
            LOG.info("[ChunkRender] - Diag - resident={} drawn={} culled={} HOLES(visible,generated,non-empty,no-mesh)={} "
                            + "| uploads={} arenaFails={} meshQueue={} uploadQueue={} retired={} loadedChunks={} | arena[{}]",
                    meshes.size(), chunksRendered, chunksCulled, chunksMissingMesh,
                    uploadsSinceLog, uploadFailuresSinceLog,
                    meshBuilder.queueSize(), meshBuilder.uploadQueueSize(),
                    retired.size(), chunkManager.getTotalChunks(),
                    engine.chunkArenaStats());
            uploadsSinceLog = 0;
            uploadFailuresSinceLog = 0;
        }
    }

    /**
     * Drains up to {@link #MAX_UPLOADS_PER_FRAME} finished CPU meshes from the
     * builder and uploads them into the geometry arena, retiring any previous mesh
     * for the same chunk for deferred disposal. Must run on the render thread,
     * outside the frame's record/submit window.
     */
    public void processUploads() {
        for (int i = 0; i < MAX_UPLOADS_PER_FRAME; i++) {
            ChunkMeshData data = meshBuilder.pollUpload();
            if (data == null) {
                break;
            }

            long key = packKey(data.pos());

            // An empty mesh: the chunk has no visible faces (all air, or fully
            // enclosed solid). Drop any mesh and record it as legitimately
            // mesh-less so it is not counted as a hole.
            if (data.isEmpty()) {
                ArenaMesh previous = meshes.remove(key);
                if (previous != null) {
                    retire(previous);
                }
                meshedEmpty.add(key);
                continue;
            }
            meshedEmpty.remove(key);

            // Bake the chunk's world origin into the vertices so the arena can be
            // drawn with a single shared identity transform.
            float originX = data.pos().x() * (float) Chunk.SIZE;
            float originY = data.pos().y() * (float) Chunk.SIZE;
            float originZ = data.pos().z() * (float) Chunk.SIZE;
            ArenaMesh mesh = engine.uploadChunkGeometry(
                    data.toWorldMeshData(originX, originY, originZ));

            if (mesh != null) {
                // Swap the new mesh in and retire the old one only AFTER the new
                // upload succeeds. The previous code removed-then-uploaded, so an
                // upload that failed on a full arena left the chunk with no mesh
                // until a later frame freed space - the source of the flicker where
                // a block edit made a chunk vanish and reappear on alternating
                // edits. Uploading first means a full arena keeps the last good
                // geometry visible instead of blinking out.
                ArenaMesh previous = meshes.put(key, mesh);
                if (previous != null) {
                    retire(previous);
                }
                uploadsSinceLog++;
            } else {
                // Arena full - keep the existing mesh (if any) rendering and drop
                // this update. It re-uploads whenever the chunk is next re-meshed.
                uploadFailuresSinceLog++;
            }
        }

        // Submit and wait on this frame's whole batch of uploads at once (a single
        // fence), so the uploaded meshes are on the GPU before the frame draws.
        engine.flushChunkUploads();
    }

    /**
     * Retires GPU meshes whose chunks are no longer loaded, deferring their
     * disposal until in-flight frames that may reference them have completed.
     */
    public void pruneOrphans() {
        Iterator<Map.Entry<Long, ArenaMesh>> it = meshes.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, ArenaMesh> entry = it.next();
            long key = entry.getKey();
            if (chunkManager.getChunk(unpackX(key), unpackY(key), unpackZ(key)) == null) {
                retire(entry.getValue());
                it.remove();
            }
        }
        meshedEmpty.removeIf(key ->
                chunkManager.getChunk(unpackX(key), unpackY(key), unpackZ(key)) == null);
    }

    private void retire(ArenaMesh mesh) {
        retired.addLast(new Retired(mesh, frameCounter + RETIREMENT_DELAY_FRAMES));
    }

    // ===============================================================
    // Submission
    // ===============================================================

    /**
     * Submits the visible chunk meshes to the draw list's batched arena channel,
     * culling in two phases so only geometry inside the view frustum is submitted.
     *
     * <p>Broad phase: {@link ChunkManager#getVisibleRegions} drops whole regions
     * beyond the render distance with a cheap per-region distance test. Narrow
     * phase: each chunk in a surviving region is tested against the camera frustum
     * using its world-space bounding box. Chunks that pass and have an uploaded
     * arena mesh are added to the batched channel; Helios then draws the entire
     * batch with one indexed indirect call. No per-chunk transform or material is
     * needed &mdash; positions are baked into the arena vertices and material is
     * selected per vertex through the bindless system.
     *
     * @param draws the frame draw list to populate.
     */
    public void submit(DrawList draws) {
        chunksRendered = 0;
        chunksCulled = 0;
        chunksMissingMesh = 0;

        Vec3d camPos = camera.getPos();
        float camX = (float) camPos.getX();
        float camY = (float) camPos.getY();
        float camZ = (float) camPos.getZ();

        // Broad-phase distance bound in blocks: the loaded horizontal render
        // radius plus one region of margin so edge regions are not popped
        // prematurely.
        float maxDistance = chunkManager.horizontalRenderDistance() * (float) Chunk.SIZE
                + Region.BLOCK_SIZE;

        for (Region region : chunkManager.getVisibleRegions(camX, camY, camZ, maxDistance)) {
            for (Chunk chunk : region.getChunks()) {
                long key = packKey(chunk.getChunkX(), chunk.getChunkY(), chunk.getChunkZ());
                ArenaMesh mesh = meshes.get(key);
                if (mesh == null) {
                    // A real hole: a generated chunk that has blocks AND visible
                    // geometry (not fully enclosed) but whose mesh is not uploaded.
                    // Fully-solid enclosed chunks (meshedEmpty) are invisible and
                    // excluded so the count reflects only genuinely missing surfaces.
                    if (chunk.isGenerated() && !chunk.isEmpty() && !meshedEmpty.contains(key)) {
                        chunksMissingMesh++;
                    }
                    continue;
                }

                float minX = chunk.getChunkX() * (float) Chunk.SIZE;
                float minY = chunk.getChunkY() * (float) Chunk.SIZE;
                float minZ = chunk.getChunkZ() * (float) Chunk.SIZE;

                // Per-chunk frustum test against the chunk's world-space cube AABB.
                if (!camera.isAabbVisible(minX, minY, minZ,
                        minX + Chunk.SIZE, minY + Chunk.SIZE, minZ + Chunk.SIZE)) {
                    chunksCulled++;
                    continue;
                }

                draws.drawBatched(mesh);
                chunksRendered++;
            }
        }
    }

    // ===============================================================
    // Lifecycle & Stats
    // ===============================================================

    public int chunksRendered() {
        return chunksRendered;
    }

    /** @return the number of chunks skipped by frustum/distance culling last frame. */
    public int chunksCulled() {
        return chunksCulled;
    }

    public int uploadedMeshCount() {
        return meshes.size();
    }

    /** Disposes every uploaded and retired chunk mesh. Call on shutdown, render thread only. */
    public void dispose() {
        engine.waitIdle();
        for (ArenaMesh mesh : meshes.values()) {
            mesh.dispose();
        }
        meshes.clear();
        for (Retired r : retired) {
            r.mesh.dispose();
        }
        retired.clear();
        meshedEmpty.clear();
        LOG.info("[ChunkRender] - Shutdown - Released all chunk meshes");
    }

    // ===============================================================
    // Key Packing
    // ===============================================================

    /*
     * Meshes are keyed by the same 21-bit-per-axis packed chunk coordinate the
     * chunk manager uses, so the render cache and the world cache share one
     * addressing scheme and the submit loop needs no coordinate object.
     */

    private static long packKey(ChunkPos pos) {
        return packKey(pos.x(), pos.y(), pos.z());
    }

    private static long packKey(int chunkX, int chunkY, int chunkZ) {
        return ((chunkX & 0x1FFFFFL) << 42)
                | ((chunkY & 0x1FFFFFL) << 21)
                | (chunkZ & 0x1FFFFFL);
    }

    private static int unpackX(long key) {
        return signExtend21((int) ((key >> 42) & 0x1FFFFFL));
    }

    private static int unpackY(long key) {
        return signExtend21((int) ((key >> 21) & 0x1FFFFFL));
    }

    private static int unpackZ(long key) {
        return signExtend21((int) (key & 0x1FFFFFL));
    }

    private static int signExtend21(int value) {
        return (value & 0x100000) != 0 ? (value | ~0x1FFFFF) : value;
    }

    // ===============================================================
    // Inner Types
    // ===============================================================

    /**
     * A mesh awaiting deferred disposal once every frame that could reference it
     * has completed. Deferring the arena {@link ArenaMesh#dispose() free} past the
     * in-flight window is what prevents a freed arena slot from being reused for a
     * new upload while an already-submitted frame still draws the old geometry.
     *
     * @param mesh           the arena mesh to free.
     * @param disposeAtFrame the frame counter value at which disposal is safe.
     */
    private record Retired(ArenaMesh mesh, long disposeAtFrame) {
    }
}
