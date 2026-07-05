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
    private static final int MAX_UPLOADS_PER_FRAME = 8;

    private final ChunkManager chunkManager;
    private final ChunkMeshBuilder meshBuilder;
    private final HeliosRenderEngine engine;

    private final Map<ChunkPos, GpuMesh> meshes = new HashMap<>();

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
     * Drains up to {@link #MAX_UPLOADS_PER_FRAME} finished CPU meshes from the
     * builder and uploads them, replacing any previous mesh for the same chunk.
     * Must run on the render thread.
     */
    public void processUploads() {
        for (int i = 0; i < MAX_UPLOADS_PER_FRAME; i++) {
            ChunkMeshData data = meshBuilder.pollUpload();
            if (data == null) {
                break;
            }

            GpuMesh previous = meshes.remove(data.pos());
            if (previous != null) {
                previous.dispose();
            }
            if (data.isEmpty()) {
                continue;
            }
            meshes.put(data.pos(), engine.uploadMesh(data.toMeshData()));
        }
    }

    /**
     * Disposes GPU meshes whose chunks are no longer loaded, keeping GPU memory
     * aligned with the loaded set.
     */
    public void pruneOrphans() {
        Iterator<Map.Entry<ChunkPos, GpuMesh>> it = meshes.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<ChunkPos, GpuMesh> entry = it.next();
            ChunkPos pos = entry.getKey();
            if (chunkManager.getChunk(pos.x(), pos.z()) == null) {
                entry.getValue().dispose();
                it.remove();
            }
        }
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

    /** Disposes every uploaded chunk mesh. Call on shutdown, render thread only. */
    public void dispose() {
        for (GpuMesh mesh : meshes.values()) {
            mesh.dispose();
        }
        meshes.clear();
        LOG.info("[ChunkRender] - Shutdown - Released all chunk meshes");
    }
}
