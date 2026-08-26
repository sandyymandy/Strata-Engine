package engine.helios.rendering.rendering;

import engine.helios.rendering.addon.ShaderPack;
import engine.helios.rendering.backend.RenderBackend;
import engine.helios.rendering.backend.RenderSurface;
import engine.helios.rendering.window.Window;
import engine.helios.rendering.backend.vulkan.VulkanBackend;
import engine.helios.rendering.rendering.frame.GeometrySubmitter;
import engine.helios.rendering.rendering.frame.UiDrawData;
import engine.helios.rendering.rendering.light.SceneLighting;
import engine.helios.rendering.rendering.mesh.ArenaMesh;
import engine.helios.rendering.rendering.mesh.GpuMesh;
import engine.helios.rendering.rendering.mesh.MeshData;
import engine.helios.rendering.util.HeliosLog;
import engine.helios.rendering.util.RenderInitException;
import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.ResourceManager;
import engine.strata.client.render.Camera;

import java.nio.ByteBuffer;
import java.nio.file.Path;

/**
 * The public entry point into the Helios render engine — the <em>only</em> type the rest of
 * the engine is expected to hold. It wires a presentable {@link RenderSurface} to a
 * {@link RenderBackend} and exposes an API-agnostic surface for uploading geometry,
 * activating shader packs and driving frames.
 *
 * <p>Everything heavier — the Vulkan instance, device and swapchain, the deferred
 * G-buffer, the render passes and all synchronisation — is owned behind the backend. No
 * {@code Vk*} or GLFW type is ever exposed from here.
 *
 * <p>Typical lifecycle, driven from the base plugin's load phase:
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
     * Creates a render engine and brings its device, swapchain and G-buffer up before
     * returning. Any failure along the way throws {@link RenderInitException}.
     *
     * @param resources            the addon virtual filesystem shaders and textures stream
     *                             from.
     * @param shaderCacheDirectory where runtime-compiled SPIR-V is cached. The caller
     *                             resolves it through its own context-bound file system
     *                             rather than assuming a layout.
     */
    public static HeliosRenderEngine create(RenderEngineConfig config,
                                            ResourceManager resources,
                                            Path shaderCacheDirectory) {
        if (config == null) {
            throw new RenderInitException(
                    "RenderEngineConfig must not be null");
        }
        if (resources == null) {
            throw new RenderInitException(
                    "A ResourceManager is required so Helios can stream "
                            + "shader and texture assets from the addon virtual filesystem");
        }
        if (shaderCacheDirectory == null) {
            throw new RenderInitException(
                    "A shader cache directory Path is required so "
                            + "runtime-compiled GLSL shader packs can be cached across frames");
        }

        RenderSurface surface = createSurface(config);
        RenderBackend backend = new VulkanBackend(resources, shaderCacheDirectory);
        backend.initialize(config, surface);

        LOG.info("Helios render engine created");
        return new HeliosRenderEngine(config, surface, backend);
    }

    private static RenderSurface createSurface(RenderEngineConfig config) {
        return new Window(config);
    }

    // ===============================================================
    // Resources
    // ===============================================================

    /** Uploads CPU geometry into device-local memory, returning a disposable handle. */
    public GpuMesh uploadMesh(MeshData data) {
        ensureLive();
        return backend.uploadMesh(data);
    }

    /**
     * Uploads indexed, world-space chunk geometry into the shared arena, whose handle draws
     * through the batched indirect path so the whole visible chunk set renders in one call.
     * The bounds are world-space and feed the GPU occlusion pass.
     *
     * @return an arena mesh handle, or {@code null} if the arena is full.
     */
    public ArenaMesh uploadChunkGeometry(
            MeshData data,
            float minX, float minY, float minZ,
            float maxX, float maxY, float maxZ) {
        ensureLive();
        return backend.uploadChunkGeometry(data, minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** A one-line diagnostic snapshot of the chunk geometry arena's occupancy. */
    public String chunkArenaStats() {
        ensureLive();
        return backend.chunkArenaStats();
    }

    /**
     * Opens this frame's chunk-upload staging slot. Call once per frame before any
     * upload; uploads queued on the previous frame have completed once it returns.
     */
    public void beginChunkUploadFrame() {
        ensureLive();
        backend.beginChunkUploadFrame();
    }

    /** Where the last batch of chunk uploads spent render-thread time. */
    public String chunkUploadStats() {
        ensureLive();
        return backend.chunkUploadStats();
    }

    /**
     * The geometry arena's occupancy in {@code [0, 1]} — the larger of vertex and index
     * usage — so callers can gate arena-relief work on real memory pressure.
     */
    public float chunkArenaPressure() {
        ensureLive();
        return backend.chunkArenaPressure();
    }

    /**
     * A one-line snapshot of the last frame's post-occlusion GPU draw counts — what
     * occlusion culling actually left to draw.
     */
    public String occlusionDrawStats() {
        ensureLive();
        return backend.occlusionDrawStats();
    }

    /**
     * Submits the chunk geometry uploads accumulated this frame <em>without</em> waiting on
     * them. Call once per frame after queuing uploads and before rendering. The geometry is
     * on the GPU by the next frame, so a freshly uploaded mesh must be kept out of this
     * frame's draw list.
     */
    public void flushChunkUploads() {
        ensureLive();
        backend.flushChunkUploads();
    }

    /**
     * Whether a resident chunk's occlusion slot was confirmed visible in the last completed
     * pass, so a chunk hidden for a sustained streak can be evicted from the arena rather
     * than only skipped in the draw list.
     */
    public boolean isChunkSlotVisible(int slotId) {
        ensureLive();
        return backend.isChunkSlotVisible(slotId);
    }

    // ===============================================================
    // LOD Node Traversal
    // ===============================================================

    /** Whether the GPU LOD octree path is active this run. */
    public boolean isLodActive() {
        ensureLive();
        return backend.isLodActive();
    }

    /** Uploads the CPU node mirror into the current frame's LOD node buffer. */
    public void syncLodNodes(ByteBuffer nodeMirror, int nodeCount) {
        ensureLive();
        backend.syncLodNodes(nodeMirror, nodeCount);
    }

    /** Writes one geometry's draw parameters into the current frame's LOD draw-params table. */
    public void setLodDrawParams(int geometryId, int indexCount, int firstIndex, int vertexOffset) {
        ensureLive();
        backend.setLodDrawParams(geometryId, indexCount, firstIndex, vertexOffset);
    }

    /** Clears a geometry's LOD draw params so a freed arena slot never draws. */
    public void clearLodDrawParams(int geometryId) {
        ensureLive();
        backend.clearLodDrawParams(geometryId);
    }

    /** Stages the LOD traversal's first frontier (top root node ids) for the current frame. */
    public void seedLodTraversal(int[] rootNodeIds, int count) {
        ensureLive();
        backend.seedLodTraversal(rootNodeIds, count);
    }

    /** A one-line snapshot of the last frame's LOD traversal counts. */
    public String lodStats() {
        ensureLive();
        return backend.lodStats();
    }

    /**
     * Activates a shader pack, streaming and validating every stage it names. Packs resolve
     * through the addon resource manager, so calling this after an addon reload rebinds the
     * pipeline to the overriding pack — the mechanism behind shader hot-swap.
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
     * @param deltaSeconds wall-clock seconds since the previous frame.
     * @param partialTicks fixed-tick interpolation factor in {@code [0,1]}.
     */
    public void renderFrame(Camera camera,
                            SceneLighting lighting,
                            float deltaSeconds,
                            float partialTicks,
                            GeometrySubmitter submitter) {
        ensureLive();
        backend.renderFrame(camera, lighting, deltaSeconds, partialTicks, submitter);
    }

    /** Pumps the surface's platform event queue. Call once per frame. */
    public void pollEvents() {
        ensureLive();
        window.pollEvents();
    }

    /**
     * Brings the window to the front and gives it input focus. Call once after
     * initialisation completes and before the frame loop begins.
     */
    public void focusWindow() {
        ensureLive();
        window.focus();
    }

    /** Whether the surface has been asked to close. */
    public boolean shouldClose() {
        return window.shouldClose();
    }

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /**
     * Blocks until all GPU work is complete. Call before a hot-swap reload that re-streams
     * addon assets in-flight frames are using.
     */
    public void waitIdle() {
        ensureLive();
        backend.waitIdle();
    }

    /** Tears down the backend and surface, releasing every GPU and window resource. */
    public void shutdown() {
        if (shutdown) {
            return;
        }
        backend.shutdown();
        shutdown = true;
        LOG.info("Helios render engine shut down");
    }

    public RenderEngineConfig config() {
        return config;
    }

    /**
     * The native GLFW window handle behind the render surface, for subsystems attaching
     * their own window callbacks. Zero if the surface has no native window.
     */
    public long windowHandle() {
        return window.nativeWindowHandle();
    }

    /**
     * Submits screen-space UI geometry to draw as an overlay in the next frame, or
     * {@code null} to draw none. A dedicated orthographic pass draws it over the presented
     * image; it never touches the deferred pipeline.
     */
    public void submitUi(UiDrawData uiData) {
        backend.submitUi(uiData);
    }

    /**
     * Selects V-Synced or non-V-Synced presentation, rebuilding the swapchain if the mode
     * changes. Main loop thread only.
     */
    public void setVsync(boolean vsync) {
        ensureLive();
        backend.setVsync(vsync);
    }

    /** Enables or disables the debug chunk-geometry wireframe overlay. */
    public void setWireframe(boolean wireframe) {
        ensureLive();
        backend.setWireframe(wireframe);
    }

    /** Whether the debug wireframe overlay is enabled. */
    public boolean isWireframe() {
        ensureLive();
        return backend.isWireframe();
    }

    public RenderSurface renderSurface() {
        return window;
    }

    /**
     * Resolves a texture identifier to the bindless slot a material record stores, loading
     * it from the addon virtual filesystem on first request. A missing or undecodable
     * texture resolves to the shared missing-texture slot.
     */
    public int resolveTexture(Identifier textureId) {
        ensureLive();
        return backend.resolveTexture(textureId);
    }

    /**
     * Uploads {@code count} baked material records, 48 bytes each, into the global storage
     * buffer the geometry pass indexes per vertex.
     */
    public void uploadMaterials(ByteBuffer packed, int count) {
        ensureLive();
        backend.uploadMaterials(packed, count);
    }

    private void ensureLive() {
        if (shutdown) {
            throw new RenderInitException(
                    "Render engine has been shut down and cannot be reused");
        }
    }
}
