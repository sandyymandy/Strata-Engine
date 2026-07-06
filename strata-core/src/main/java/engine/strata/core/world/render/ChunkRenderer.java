package engine.strata.core.world.render;

import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.chunk.Chunk;
import engine.strata.core.world.chunk.ChunkManager;
import engine.strata.core.world.chunk.ChunkPos;
import engine.strata.core.world.chunk.SubChunk;
import engine.strata.core.world.mesh.ChunkMeshBuilder;
import engine.strata.core.world.mesh.ChunkMeshData;
import engine.helios.rendering.HeliosRenderEngine;
import engine.helios.rendering.frame.DrawList;
import engine.helios.rendering.mesh.GpuMesh;
import engine.helios.rendering.pbr.PbrMaterial;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4f;
import org.joml.Vector4f;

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
 * <p>Draw-call minimization: each chunk is a single indexed {@link GpuMesh}, so a
 * chunk contributes exactly one draw regardless of how many blocks it contains,
 * and fully-occluded interior faces were already removed by the mesher. Meshes
 * are uploaded on the render thread by draining the builder's upload queue a
 * bounded number per frame to avoid frame spikes, and pruned when their chunk
 * unloads so GPU memory tracks the loaded set.
 *
 * <p>Chunk vertices are chunk-local, so each mesh is positioned with a cheap
 * per-chunk translation matrix rather than baking world coordinates into the
 * vertices &mdash; keeping coordinates small and precise far from the origin.
 */
public final class ChunkRenderer {

    private static final Logger LOG = CoreLogger.get(ChunkRenderer.class);

    /** Upper bound on mesh uploads processed per frame, to smooth frame time. */
    private static final int MAX_UPLOADS_PER_FRAME = 3;

    private final ChunkManager chunkManager;
    private final ChunkMeshBuilder meshBuilder;
    private final HeliosRenderEngine engine;

    private final Map<ChunkPos, GpuMesh> meshes = new HashMap<>();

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

    /** Chunk terrain shares one non-metallic material; colour comes per-vertex. */
    private final PbrMaterial chunkMaterial = new PbrMaterial(
            null, null, null, null, null,
            new Vector4f(1.0f, 1.0f, 1.0f, 1.0f), 0.0f, 0.9f,
            new Vector4f(0.0f, 0.0f, 0.0f, 0.0f), 0.0f);

    private int chunksRendered = 0;

    // ===============================================================
    // Construction
    // ===============================================================

    public ChunkRenderer(ChunkManager chunkManager, ChunkMeshBuilder meshBuilder,
                         HeliosRenderEngine engine) {
        this.chunkManager = chunkManager;
        this.meshBuilder = meshBuilder;
        this.engine = engine;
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
    }

    /**
     * Drains up to {@link #MAX_UPLOADS_PER_FRAME} finished CPU meshes from the
     * builder and uploads them, retiring any previous mesh for the same chunk for
     * deferred disposal. Must run on the render thread, outside the frame's
     * record/submit window.
     */
    public void processUploads() {
        for (int i = 0; i < MAX_UPLOADS_PER_FRAME; i++) {
            ChunkMeshData data = meshBuilder.pollUpload();
            if (data == null) {
                break;
            }

            GpuMesh previous = meshes.remove(data.pos());
            if (previous != null) {
                retire(previous);
            }
            if (data.isEmpty()) {
                continue;
            }
            meshes.put(data.pos(), engine.uploadMesh(data.toMeshData()));
        }
    }

    /**
     * Retires GPU meshes whose chunks are no longer loaded, deferring their
     * disposal until in-flight frames that may reference them have completed.
     */
    public void pruneOrphans() {
        Iterator<Map.Entry<ChunkPos, GpuMesh>> it = meshes.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<ChunkPos, GpuMesh> entry = it.next();
            ChunkPos pos = entry.getKey();
            if (chunkManager.getChunk(pos.x(), pos.z()) == null) {
                retire(entry.getValue());
                it.remove();
            }
        }
    }

    private void retire(GpuMesh mesh) {
        retired.addLast(new Retired(mesh, frameCounter + RETIREMENT_DELAY_FRAMES));
    }

    // ===============================================================
    // Submission
    // ===============================================================

    /**
     * Submits every uploaded chunk mesh to the draw list with its per-chunk
     * translation. Called from the game's frame callback inside the geometry
     * pass.
     *
     * @param draws the frame draw list to populate.
     */
    public void submit(DrawList draws) {
        chunksRendered = 0;
        Matrix4f transform = new Matrix4f();
        for (Map.Entry<ChunkPos, GpuMesh> entry : meshes.entrySet()) {
            ChunkPos pos = entry.getKey();
            transform.identity().setTranslation(
                    pos.x() * (float) SubChunk.SIZE,
                    0.0f,
                    pos.z() * (float) SubChunk.SIZE);
            draws.draw(entry.getValue(), chunkMaterial, transform);
            chunksRendered++;
        }
    }

    // ===============================================================
    // Lifecycle & Stats
    // ===============================================================

    public int chunksRendered() {
        return chunksRendered;
    }

    public int uploadedMeshCount() {
        return meshes.size();
    }

    /** Disposes every uploaded and retired chunk mesh. Call on shutdown, render thread only. */
    public void dispose() {
        engine.waitIdle();
        for (GpuMesh mesh : meshes.values()) {
            mesh.dispose();
        }
        meshes.clear();
        for (Retired r : retired) {
            r.mesh.dispose();
        }
        retired.clear();
        LOG.info("[ChunkRender] - Shutdown - Released all chunk meshes");
    }

    // ===============================================================
    // Inner Types
    // ===============================================================

    /**
     * A mesh awaiting deferred disposal once every frame that could reference it
     * has completed.
     *
     * @param mesh           the mesh to dispose.
     * @param disposeAtFrame the frame counter value at which disposal is safe.
     */
    private record Retired(GpuMesh mesh, long disposeAtFrame) {
    }
}
