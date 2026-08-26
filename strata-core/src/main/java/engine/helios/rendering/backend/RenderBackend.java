package engine.helios.rendering.backend;

import engine.helios.rendering.addon.ShaderPack;
import engine.helios.rendering.rendering.RenderEngineConfig;
import engine.helios.rendering.rendering.frame.GeometrySubmitter;
import engine.helios.rendering.rendering.light.SceneLighting;
import engine.helios.rendering.rendering.frame.UiDrawData;
import engine.helios.rendering.rendering.mesh.ArenaMesh;
import engine.helios.rendering.rendering.mesh.GpuMesh;
import engine.helios.rendering.rendering.mesh.MeshData;
import engine.helios.rendering.util.RenderInitException;
import engine.strata.api.registry.Identifier;
import engine.strata.client.render.Camera;

import java.nio.ByteBuffer;

/**
 * The GPU device and frame-driving abstraction Helios sits on.
 *
 * <p>One implementation exists today, the Vulkan backend, but every raw graphics call
 * lives behind this interface: upload geometry, build shader programs from a pack, render
 * a frame by handing back a submitter. <b>No {@code Vk*} type ever crosses this
 * boundary.</b>
 *
 * <p>The backend owns the swapchain, the deferred G-buffer, the render passes, the
 * per-frame synchronisation and the command buffers, and recreates the swapchain and
 * G-buffer transparently on surface resize.
 */
public interface RenderBackend {

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /**
     * Initialises the device, swapchain, deferred G-buffer and per-frame synchronisation
     * against a presentable surface.
     *
     * @throws RenderInitException if device setup fails.
     */
    void initialize(RenderEngineConfig config, RenderSurface surface);

    /**
     * Blocks until the device is idle, then releases every GPU resource the backend owns.
     * Idempotent.
     */
    void shutdown();

    /**
     * Blocks until all in-flight GPU work has completed, before disposing shared resources
     * or performing a hot-swap reload.
     */
    void waitIdle();

    // ===============================================================
    // Resources
    // ===============================================================

    /** Uploads CPU geometry into device-local memory, returning an opaque handle. */
    GpuMesh uploadMesh(MeshData data);

    /**
     * Uploads indexed chunk geometry into the shared arena, drawn through the batched
     * indirect path rather than as a standalone mesh. Vertices must already be in world
     * space, and the world-space bounding box feeds the GPU occlusion pass — a conservative
     * superset is safe, and for a chunk it is simply the chunk's cube.
     *
     * @return an arena handle, or {@code null} if the arena is full.
     */
    ArenaMesh uploadChunkGeometry(
            MeshData data,
            float minX, float minY, float minZ,
            float maxX, float maxY, float maxZ);

    /**
     * Opens the frame's chunk-upload staging slot, waiting on the submission that last
     * used it. Call once per frame before any upload; geometry submitted on earlier
     * frames is complete once it returns.
     */
    void beginChunkUploadFrame();

    /** A one-line diagnostic snapshot of the chunk geometry arena's occupancy. */
    String chunkArenaStats();

    /**
     * Where the last batch of chunk uploads spent render-thread time — staging, copy and
     * fence wait — with the worst batch so far. Streaming cost is a spike, so the peak is
     * the number that matches what a player feels.
     */
    String chunkUploadStats();

    /**
     * How close the geometry arena is to full, in {@code [0, 1]} — the larger of its vertex
     * and index usage, or {@code 0} with no arena. Callers decide from it whether
     * reclaiming space is worthwhile.
     */
    float chunkArenaPressure();

    /**
     * A one-line snapshot of the last frame's post-occlusion GPU draw counts. Unlike the
     * CPU-side submit count, this is what occlusion actually left to draw.
     */
    String occlusionDrawStats();

    /**
     * Submits the chunk geometry uploads accumulated this frame without waiting for them.
     * Call once per frame after queuing uploads.
     *
     * <p><b>The geometry is on the GPU by the next frame, not this one</b>, so callers must
     * withhold a freshly uploaded mesh from the draw list until then. Waiting here instead
     * costs several milliseconds of every streaming frame.
     */
    void flushChunkUploads();

    /**
     * Whether a resident {@link ArenaMesh#slotId() slot} was confirmed visible in the last
     * completed occlusion pass, so callers can gate mesh <em>residency</em> and not just
     * the draw list.
     *
     * <p>Answers {@code true} whenever GPU occlusion is disabled or unavailable, so the
     * default is "never evict" rather than a false negative with no real signal behind it.
     */
    boolean isChunkSlotVisible(int slotId);

    // ===============================================================
    // LOD Node Traversal (Phase 4)
    // ===============================================================

    /** Whether the GPU LOD octree path is active this run: switched on, and resourced. */
    boolean isLodActive();

    /**
     * Uploads {@code nodeCount} packed node records, 16 bytes each, into the current
     * frame's node buffer. Call in the pre-frame phase, before {@link #renderFrame}.
     */
    void syncLodNodes(ByteBuffer nodeMirror, int nodeCount);

    /**
     * Writes one geometry's draw parameters into the current frame's LOD draw-params table,
     * so a leaf node's geometry id resolves to an indirect draw command. Offsets are into
     * the shared arena buffers.
     */
    void setLodDrawParams(int geometryId, int indexCount, int firstIndex, int vertexOffset);

    /** Clears a geometry's LOD draw params so a freed arena slot never draws. */
    void clearLodDrawParams(int geometryId);

    /**
     * Stages the LOD traversal's first frontier — the first {@code count} top-level root
     * node ids. Call in the pre-frame phase, before {@link #renderFrame}.
     */
    void seedLodTraversal(int[] rootNodeIds, int count);

    /** A one-line snapshot of the last frame's LOD traversal counts, for diagnostics. */
    String lodStats();

    /**
     * Compiles and links every pipeline program a shader pack names, streaming each stage's
     * SPIR-V from the addon virtual filesystem, and makes it the active pack. Programs
     * built for the old pack are disposed once no longer in flight.
     *
     * @throws RenderInitException if any stage fails to build.
     */
    void useShaderPack(ShaderPack pack);

    // ===============================================================
    // Bindless Textures & Materials
    // ===============================================================

    /**
     * Resolves a texture identifier, under {@code textures/}, to the bindless slot index a
     * material record stores — loading it from the addon virtual filesystem on first
     * request. A missing or undecodable texture resolves to the shared missing-texture slot
     * rather than failing.
     */
    int resolveTexture(Identifier textureId);

    /**
     * Uploads {@code count} baked material records, packed to match the shader struct, into
     * the global storage buffer the geometry pass indexes per vertex.
     */
    void uploadMaterials(ByteBuffer packed, int count);

    // ===============================================================
    // Frame
    // ===============================================================

    /**
     * Renders one complete deferred frame: acquire an image, run the geometry pass
     * (invoking {@code submitter}), light the G-buffer, tonemap, present.
     *
     * <p>An out-of-date swapchain — the surface resized — is recreated, and presentation
     * skipped for that frame, rather than failing.
     *
     * @param deltaSeconds wall-clock seconds since the previous frame.
     * @param partialTicks fixed-tick interpolation factor in {@code [0,1]}.
     */
    void renderFrame(Camera camera,
                     SceneLighting lighting,
                     float deltaSeconds,
                     float partialTicks,
                     GeometrySubmitter submitter);

    /**
     * Sets the UI geometry to draw as a screen-space overlay, consumed by the following
     * {@link #renderFrame}. {@code null} or empty draws no UI.
     */
    void submitUi(UiDrawData uiData);

    /**
     * Selects the present mode: FIFO when {@code true}, mailbox or immediate when
     * {@code false}. A change rebuilds the swapchain, and the current value is a no-op.
     * Render thread only, outside a frame's record window.
     */
    void setVsync(boolean vsync);

    /**
     * Enables the debug wireframe overlay, which redraws chunk geometry in line polygon
     * mode over the shaded surfaces so greedy-meshed quads are visible. Cheap to toggle; no
     * swapchain rebuild.
     */
    void setWireframe(boolean wireframe);

    /** Whether the debug wireframe overlay is enabled. */
    boolean isWireframe();
}
