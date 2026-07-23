package engine.helios.rendering.rendering;

import engine.helios.rendering.addon.ShaderPack;
import engine.helios.rendering.backend.RenderBackend;
import engine.helios.rendering.backend.RenderSurface;
import engine.helios.rendering.window.Window;
import engine.helios.rendering.backend.vulkan.VulkanBackend;
import engine.helios.rendering.rendering.frame.GeometrySubmitter;
import engine.helios.rendering.rendering.light.SceneLighting;
import engine.helios.rendering.rendering.mesh.GpuMesh;
import engine.helios.rendering.rendering.mesh.MeshData;
import engine.helios.rendering.util.HeliosLog;
import engine.helios.rendering.util.RenderInitException;
import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.ResourceManager;
import engine.strata.core.client.frontend.render.Camera;

import java.nio.ByteBuffer;
import java.nio.file.Path;

// ===============================================================
// HeliosRenderEngine
// ===============================================================

/**
 * The public entry point into the Helios render engine.
 *
 * <p>Helios is the heavyweight rendering system that lives in {@code strata-core}
 * per the master architecture, keeping the Loader entirely free of graphics
 * logic. This facade is the <em>only</em> type Strata Core is expected to hold:
 * it wires a presentable {@link RenderSurface} to a Vulkan {@link RenderBackend}
 * and exposes a small, API-agnostic surface for uploading geometry, activating
 * PBR shader packs, and driving frames.
 *
 * <p>Every heavier concern &mdash; the Vulkan instance/device/swapchain, the
 * deferred G-buffer, the render passes, and all synchronization &mdash; is owned
 * behind the backend abstraction. No {@code Vk*} or GLFW type is ever exposed
 * from this class, which is what keeps Strata Core rendering-API-agnostic.
 *
 * <p>Typical lifecycle, driven from the Base Plugin's load phase:
 * <pre>{@code
 * HeliosRenderEngine engine = HeliosRenderEngine.create(
 *         RenderEngineConfig.windowed("StrataEngine", 1280, 720),
 *         resources,
 *         instanceRoot.resolve(".cache").resolve("shaders"));
 * engine.useShaderPack(ShaderPack.DEFAULT);
 * GpuMesh mesh = engine.uploadMesh(meshData);
 * while (!engine.shouldClose()) {
 *     engine.pollEvents();
 *     engine.renderFrame(camera, lighting, dt, partialTicks, (frame, draws) -> {
 *         draws.draw(mesh, material, transform);
 *     });
 * }
 * engine.shutdown();
 * }</pre>
 */
public final class HeliosRenderEngine {

    private static final HeliosLog LOG = HeliosLog.of("Engine");

    private final RenderEngineConfig config;
    private final RenderSurface window;
    private final RenderBackend backend;

    private boolean shutdown = false;

    // ===============================================================
    // Construction
    // ===============================================================

    private HeliosRenderEngine(RenderEngineConfig config,
                               RenderSurface window,
                               RenderBackend backend) {
        this.config       = config;
        this.window       = window;
        this.backend      = backend;
    }

    /**
     * Creates and fully initializes a render engine for the given configuration.
     *
     * <p>The  Vulkan backend is created against the shared addon
     * {@link ResourceManager} (the source of all shader and texture assets) and a
     * runtime shader-compilation cache directory, and the device/swapchain/
     * G-buffer are brought up before this returns. Any failure along the way
     * fails fast with a {@link RenderInitException}.
     *
     * @param config               the engine configuration.
     * @param resources            the addon virtual filesystem used for shader/texture streaming.
     * @param shaderCacheDirectory the directory runtime-compiled SPIR-V is cached under; the
     *                             caller resolves this dynamically (e.g. an instance-scoped
     *                             cache subdirectory) via its own context-bound file system,
     *                             per the engine's file-system separation directive.
     * @return a ready-to-drive render engine.
     */
    public static HeliosRenderEngine create(RenderEngineConfig config,
                                            ResourceManager resources,
                                            Path shaderCacheDirectory) {
        if (config == null) {
            throw new RenderInitException(
                    "[Engine] - Error - RenderEngineConfig must not be null");
        }
        if (resources == null) {
            throw new RenderInitException(
                    "[Engine] - Error - A ResourceManager is required so Helios can stream "
                            + "shader and texture assets from the addon virtual filesystem");
        }
        if (shaderCacheDirectory == null) {
            throw new RenderInitException(
                    "[Engine] - Error - A shader cache directory Path is required so "
                            + "runtime-compiled GLSL shader packs can be cached across frames");
        }

        RenderSurface surface = createSurface(config);
        RenderBackend backend = new VulkanBackend(resources, shaderCacheDirectory);
        backend.initialize(config, surface);

        LOG.status("Ready", "Helios render engine created");
        return new HeliosRenderEngine(config, surface, backend);
    }

    private static RenderSurface createSurface(RenderEngineConfig config) {
        return new Window(config);
    }

    // ===============================================================
    // Resources
    // ===============================================================

    /**
     * Uploads CPU geometry into device-local GPU memory.
     *
     * @param data the CPU-side mesh payload.
     * @return an opaque, disposable GPU mesh handle.
     */
    public GpuMesh uploadMesh(MeshData data) {
        ensureLive();
        return backend.uploadMesh(data);
    }

    /**
     * Uploads indexed, world-space chunk geometry into the shared geometry arena.
     * The returned handle draws through the batched indirect path so the whole
     * visible chunk set renders with a single draw call.
     *
     * @param data the indexed, world-space chunk mesh.
     * @return an arena mesh handle, or {@code null} if the arena is full.
     */
    public engine.helios.rendering.rendering.mesh.ArenaMesh uploadChunkGeometry(MeshData data) {
        ensureLive();
        return backend.uploadChunkGeometry(data);
    }

    /** @return a one-line diagnostic snapshot of the chunk geometry arena's occupancy. */
    public String chunkArenaStats() {
        ensureLive();
        return backend.chunkArenaStats();
    }

    /**
     * Submits and waits on all chunk geometry uploads accumulated since the last
     * call, with a single fence. Call once per frame after queuing uploads and
     * before rendering the frame.
     */
    public void flushChunkUploads() {
        ensureLive();
        backend.flushChunkUploads();
    }

    /**
     * Activates a PBR shader pack, streaming and validating every stage it names.
     *
     * <p>Because packs are resolved through the addon resource manager, calling
     * this after an addon reload re-binds the pipeline to the overriding pack,
     * which is the mechanism behind shader hot-swap.
     *
     * @param pack the shader pack to activate (e.g. {@link ShaderPack#DEFAULT}).
     */
    public void useShaderPack(ShaderPack pack) {
        ensureLive();
        backend.useShaderPack(pack);
    }

    // ===============================================================
    // Frame Loop
    // ===============================================================

    /**
     * Renders one deferred frame, invoking {@code submitter} to collect geometry.
     *
     * @param camera       the camera view for this frame.
     * @param lighting     the scene lighting for this frame.
     * @param deltaSeconds wall-clock seconds since the previous frame.
     * @param partialTicks fixed-tick interpolation factor in {@code [0,1]}.
     * @param submitter    the callback that enqueues visible geometry.
     */
    public void renderFrame(Camera camera,
                            SceneLighting lighting,
                            float deltaSeconds,
                            float partialTicks,
                            GeometrySubmitter submitter) {
        ensureLive();
        backend.renderFrame(camera, lighting, deltaSeconds, partialTicks, submitter);
    }

    /**
     * Pumps the surface's platform event queue. Call once per frame.
     */
    public void pollEvents() {
        ensureLive();
        window.pollEvents();
    }

    /**
     * @return {@code true} once the surface has been asked to close.
     */
    public boolean shouldClose() {
        return window.shouldClose();
    }

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /**
     * Blocks until all GPU work is complete. Call before a hot-swap reload that
     * re-streams addon assets in use by in-flight frames.
     */
    public void waitIdle() {
        ensureLive();
        backend.waitIdle();
    }

    /**
     * Tears down the backend and surface, releasing every GPU and window
     * resource. Idempotent.
     */
    public void shutdown() {
        if (shutdown) {
            return;
        }
        backend.shutdown();
        shutdown = true;
        LOG.status("Shutdown", "Helios render engine shut down");
    }

    /**
     * @return the configuration this engine was created with.
     */
    public RenderEngineConfig config() {
        return config;
    }

    /**
     * Returns the native GLFW window handle backing the render surface, for
     * subsystems that attach their own window callbacks (such as the input
     * system). Zero if the surface has no native window.
     *
     * @return the GLFW window handle.
     */
    public long windowHandle() {
        return window.nativeWindowHandle();
    }

    /**
     * Returns the native GLFW window handle backing the render surface, for
     * subsystems that attach their own window callbacks (such as the input
     * system). Zero if the surface has no native window.
     *
     * @return the GLFW window handle.
     */
    /**
     * Submits screen-space UI geometry to draw as an overlay in the next frame.
     * The UI is drawn by a dedicated orthographic pass on top of the presented
     * image — it never touches the 3-D deferred pipeline.
     *
     * @param uiData the UI geometry, or {@code null} to draw nothing.
     */
    public void submitUi(engine.helios.rendering.rendering.frame.UiDrawData uiData) {
        backend.submitUi(uiData);
    }

    public RenderSurface renderSurface() {
        return window;
    }

    /**
     * Resolves a texture identifier to its bindless slot, loading it from the
     * addon virtual filesystem on first request. A missing or undecodable texture
     * resolves to the shared missing-texture slot.
     *
     * @param textureId the texture identifier.
     * @return the bindless slot to store in a material record.
     */
    public int resolveTexture(Identifier textureId) {
        ensureLive();
        return backend.resolveTexture(textureId);
    }

    /**
     * Uploads baked material records into the global material storage buffer the
     * geometry pass indexes per vertex.
     *
     * @param packed the packed material records (48 bytes each).
     * @param count  the number of records.
     */
    public void uploadMaterials(ByteBuffer packed, int count) {
        ensureLive();
        backend.uploadMaterials(packed, count);
    }

    private void ensureLive() {
        if (shutdown) {
            throw new RenderInitException(
                    "[Engine] - Error - Render engine has been shut down and cannot be reused");
        }
    }
}
