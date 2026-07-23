package engine.helios.rendering.backend;

import engine.helios.rendering.addon.ShaderPack;
import engine.helios.rendering.rendering.RenderEngineConfig;
import engine.helios.rendering.rendering.frame.GeometrySubmitter;
import engine.helios.rendering.rendering.light.SceneLighting;
import engine.helios.rendering.rendering.mesh.GpuMesh;
import engine.helios.rendering.rendering.mesh.MeshData;
import engine.helios.rendering.util.RenderInitException;
import engine.strata.api.registry.Identifier;
import engine.strata.core.client.frontend.render.Camera;

import java.nio.ByteBuffer;

// ===============================================================
// RenderBackend
// ===============================================================

/**
 * The GPU device and frame-driving abstraction that Helios sits on top of.
 *
 * <p>Exactly one implementation exists today &mdash; the Vulkan backend &mdash;
 * but every raw graphics call lives behind this interface. Strata Core (and even
 * most of Helios) drives rendering purely through these API-agnostic methods:
 * upload geometry, build shader programs from a pack, and render a frame by
 * handing back a submitter. No {@code Vk*} type ever crosses this boundary.
 *
 * <p>The backend owns the swapchain, the deferred G-buffer, the render passes,
 * the per-frame synchronization, and the command buffers. It recreates the
 * swapchain and G-buffer transparently on surface resize.
 */
public interface RenderBackend {

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /**
     * Initializes the device, swapchain, deferred G-buffer, and per-frame
     * synchronization primitives against the given surface.
     *
     * @param config  the engine configuration.
     * @param surface the presentable surface to render into.
     * @throws RenderInitException if device setup fails.
     */
    void initialize(RenderEngineConfig config, RenderSurface surface);

    /**
     * Blocks until the device is idle, then releases every GPU resource the
     * backend owns. Idempotent.
     */
    void shutdown();

    /**
     * Blocks until all in-flight GPU work has completed. Used before disposing
     * shared resources or performing a hot-swap reload.
     */
    void waitIdle();

    // ===============================================================
    // Resources
    // ===============================================================

    /**
     * Uploads CPU geometry into device-local memory.
     *
     * @param data the CPU-side mesh payload.
     * @return an opaque GPU mesh handle.
     */
    GpuMesh uploadMesh(MeshData data);

    /**
     * Uploads indexed chunk geometry into the shared geometry arena, returning an
     * {@link engine.helios.rendering.rendering.mesh.ArenaMesh} handle drawn through
     * the batched indirect path rather than a standalone mesh. Vertices are
     * expected to already be in world space.
     *
     * @param data the indexed, world-space chunk mesh.
     * @return an arena handle, or {@code null} if the arena is full.
     */
    engine.helios.rendering.rendering.mesh.ArenaMesh uploadChunkGeometry(MeshData data);

    /** @return a one-line diagnostic snapshot of the chunk geometry arena's occupancy. */
    String chunkArenaStats();

    /**
     * Submits and waits on all chunk geometry uploads accumulated since the last
     * call, with a single fence. Call once per frame after queuing uploads and
     * before the frame records its draws.
     */
    void flushChunkUploads();

    /**
     * Compiles and links every pipeline program named by a shader pack, streaming
     * each stage's SPIR-V from the addon virtual filesystem. Replaces the active
     * pack; previously built programs for the old pack are scheduled for disposal
     * once no longer in flight.
     *
     * @param pack the shader pack whose programs should become active.
     * @throws RenderInitException if any stage fails to build.
     */
    void useShaderPack(ShaderPack pack);

    // ===============================================================
    // Bindless Textures & Materials
    // ===============================================================

    /**
     * Resolves a texture identifier to its bindless slot, loading it from the
     * addon virtual filesystem on first request. A missing or undecodable texture
     * resolves to the shared missing-texture slot rather than failing.
     *
     * @param textureId the texture identifier, resolved under {@code textures/}.
     * @return the bindless slot index to store in a material record.
     */
    int resolveTexture(Identifier textureId);

    /**
     * Uploads baked material records into the global material storage buffer the
     * geometry pass indexes per vertex.
     *
     * @param packed the packed material records (matching the shader struct).
     * @param count  the number of records.
     */
    void uploadMaterials(ByteBuffer packed, int count);

    // ===============================================================
    // Frame
    // ===============================================================

    /**
     * Renders one complete deferred frame: acquire an image, run the geometry
     * pass (invoking {@code submitter}), run the lighting pass over the G-buffer,
     * run the tonemap/present pass, and present.
     *
     * <p>If the swapchain is out of date (e.g. the surface resized), the backend
     * recreates it and skips presentation for that frame rather than failing.
     *
     * @param camera       the camera view for this frame.
     * @param lighting     the scene lighting for this frame.
     * @param deltaSeconds wall-clock seconds since the previous frame.
     * @param partialTicks fixed-tick interpolation factor in {@code [0,1]}.
     * @param submitter    the callback that enqueues visible geometry.
     */
    void renderFrame(Camera camera,
                     SceneLighting lighting,
                     float deltaSeconds,
                     float partialTicks,
                     GeometrySubmitter submitter);

    /**
     * Sets the UI geometry to draw as a screen-space overlay in the next frame.
     * Passing {@code null} or empty data draws no UI. The data is consumed by
     * the following {@link #renderFrame} call.
     *
     * @param uiData the UI geometry for the next frame, or {@code null}.
     */
    void submitUi(engine.helios.rendering.rendering.frame.UiDrawData uiData);
}
