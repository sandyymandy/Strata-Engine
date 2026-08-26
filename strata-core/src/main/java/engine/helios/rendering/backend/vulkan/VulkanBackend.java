package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.addon.ShaderPack;
import engine.helios.rendering.backend.RenderBackend;
import engine.helios.rendering.backend.RenderSurface;
import engine.helios.rendering.rendering.RenderEngineConfig;
import engine.helios.rendering.rendering.frame.DrawList;
import engine.helios.rendering.rendering.frame.FrameContext;
import engine.helios.rendering.rendering.frame.GeometrySubmitter;
import engine.helios.rendering.rendering.light.SceneLighting;
import engine.helios.rendering.rendering.mesh.GpuMesh;
import engine.helios.rendering.rendering.mesh.MeshData;
import engine.helios.rendering.rendering.shader.ShaderCompilerCache;
import engine.helios.rendering.rendering.shader.ShaderSourceProvider;
import engine.helios.rendering.rendering.shader.ShaderStage;
import engine.helios.rendering.util.HeliosLog;
import engine.helios.rendering.util.RenderInitException;
import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.ResourceManager;
import engine.strata.client.render.Camera;
import engine.strata.client.ui.widget.Screen;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.file.Path;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// VulkanBackend
// ===============================================================

/**
 * The Vulkan implementation of {@link RenderBackend} and the single owner of
 * every raw Vulkan object in the engine.
 *
 * <p>This class composes the instance, device, swapchain, G-buffer, shader
 * modules, and per-frame synchronization into a working deferred pipeline, and
 * drives the frame in four ordered phases each call:
 *
 * <ol>
 *   <li><b>Acquire</b> &mdash; wait the in-flight fence, acquire a swapchain image,
 *       and open the frame's command buffer.</li>
 *   <li><b>Geometry</b> &mdash; begin the G-buffer pass and invoke the
 *       {@link GeometrySubmitter} to record visible draws.</li>
 *   <li><b>Lighting</b> &mdash; run the fullscreen deferred lighting pass reading
 *       the G-buffer, applying the active PBR shader pack.</li>
 *   <li><b>Present</b> &mdash; tonemap into the swapchain image and present.</li>
 * </ol>
 *
 * <p>On {@code VK_ERROR_OUT_OF_DATE_KHR} or a pending surface resize the
 * swapchain and everything sized to it are recreated transparently. Every failure
 * path fails fast through {@link VkCheck}. Nothing here is visible to Strata
 * Core, which only ever sees the {@link RenderBackend} interface.
 */
public final class VulkanBackend implements RenderBackend {

    private static final HeliosLog LOG = HeliosLog.of("Vulkan");

    private RenderEngineConfig config;
    private RenderSurface surface;

    private VulkanInstance instance;
    private VulkanDevice device;
    private VulkanSwapchain swapchain;
    private GBuffer gBuffer;
    private VulkanShaderModules shaderModules;
    private ShaderSourceProvider shaderSources;
    private ShaderCompilerCache shaderCompilerCache;

    private FrameSync[] frames;
    private int currentFrame = 0;

    /**
     * Render-finished semaphores, one per swapchain image, indexed by the
     * acquired image index. Presentation completion is tied to an image rather
     * than a frame-in-flight slot, so a per-image semaphore avoids reusing a
     * semaphore that a still-pending present may hold
     * ({@code VUID-vkQueueSubmit-pSignalSemaphores-00067}).
     */
    private long[] renderFinishedPerImage;

    private ShaderPack activePack;
    private final DrawList drawList = new DrawList();

    /**
     * The deferred pipelines and per-frame descriptor resources. Built lazily in
     * {@link #useShaderPack} because the graphics pipelines bake in the active
     * shader pack's modules; rebuilt when the pack changes.
     */
    private DeferredPipelines pipelines;
    private DeferredFrameResources frameResources;

    /**
     * The bindless texture registry and material storage buffer. Created once at
     * initialization (independent of the shader pack) and bound by the geometry
     * pass so every draw indexes textures and material records by integer slot.
     */
    private BindlessTextureTable bindlessTextures;
    private MaterialTable materialTable;
    private BonePaletteBuffer bonePalette;

    /**
     * The shared chunk geometry arena: one device-local vertex buffer and one
     * index buffer holding every chunk's mesh, sub-allocated per chunk. The
     * whole visible set is drawn from it with a single indexed indirect call
     * (Phase 2a of the Voxy integration plan). Created once at initialization.
     */
    private GeometryArena geometryArena;

    /**
     * Desired vertex capacity of the geometry arena, in vertices. Arena capacity is
     * measured in vertex COUNT (a chunk needs the same count regardless of the
     * per-vertex byte size), and it must cover the whole loaded working set or
     * chunks that fail to upload render as holes.
     *
     * <p>Sized from measurement: distance 16 holds ~5300 non-empty chunks on the
     * surface but ~10000 underground (the whole 3D sphere is solid/cave there, with
     * no empty sky to elide), so this is set to 64M vertices to cover the denser
     * underground working set. With the compact 36 B vertex this is a ~2.3 GB device
     * buffer. This is the <em>desired</em> size: {@link GeometryArena} scales it down
     * and retries if the GPU cannot spare that much VRAM, so a smaller card boots
     * with a smaller arena (and more holes) rather than failing. This is the ceiling
     * of the fixed-arena, mesh-everything approach &mdash; scaling to larger
     * distances or denser underground ultimately needs greedy meshing (fewer
     * vertices per chunk), occlusion culling (Phase 3, do not mesh hidden chunks),
     * or LOD (Phase 4), not an ever-bigger buffer.
     */
    private static final long ARENA_MAX_VERTICES = 64_000_000L;

    /** Index capacity of the geometry arena: 96M indices = 384 MB (1.5 idx/vertex). */
    private static final long ARENA_MAX_INDICES = 96_000_000L;

    /**
     * GPU occlusion culling: a Hi-Z depth pyramid, the compute pipelines that
     * build it and cull against it, and their buffers/descriptor sets. The chunk
     * draw list is generated on the GPU by a two-phase pass that skips chunks
     * hidden behind nearer geometry, without ever dropping visible geometry. The
     * pipelines/resources are resolution-independent and built once; the pyramid is
     * sized to the swapchain and rebuilt on resize.
     */
    private OcclusionPipelines occlusionPipelines;
    private OcclusionResources occlusionResources;
    private HiZPyramid hiZPyramid;

    /**
     * Runtime switch for GPU occlusion culling. When false the geometry pass falls
     * back to the direct single indirect draw, so occlusion can be disabled if a
     * device misbehaves without touching the rest of the pipeline.
     */
    private boolean occlusionEnabled = true;

    /**
     * Phase 4 LOD octree: the compute pipeline that walks the sparse node tree
     * (mirrored from {@code NodeManager}/{@code NodeStore} on the CPU) and its
     * per-frame buffers/descriptor sets. Reuses the same Hi-Z pyramid the occlusion
     * pass builds. Constructed only when {@link #lodEnabled}, so the default build
     * carries none of its VRAM and never compiles its shader &mdash; the working
     * chunk-render path is byte-for-byte unchanged when LOD is off.
     */
    private NodeTraversalPipelines nodeTraversalPipelines;
    private NodeTraversalResources nodeTraversalResources;

    /**
     * Runtime switch for the Phase 4 LOD octree, off by default and enabled at
     * launch with {@code -Dstrata.render.lod=true}. Independent of the occlusion
     * switch, though the traversal reuses the occlusion Hi-Z pyramid. While the LOD
     * draw path is still being brought up on device, this stays off so the shipped
     * renderer is unaffected.
     */
    private boolean lodEnabled;

    /**
     * Whether the swapchain currently presents with V-Sync (FIFO). Initialised
     * from the config and changed at runtime by {@link #setVsync(boolean)}, which
     * rebuilds the swapchain with the new present mode.
     */
    private boolean presentVsync;

    /**
     * Last read-back post-occlusion GPU draw counts (phase 1 = chunks visible last
     * frame, phase 2 = chunks newly visible after the Hi-Z test). Updated once per
     * frame after the in-flight fence signals, and surfaced through
     * {@link #occlusionDrawStats()} into the chunk renderer's diagnostic line.
     */
    private volatile int occlusionPhase1 = 0;
    private volatile int occlusionPhase2 = 0;

    /** Last read-back LOD traversal counts (render commands emitted, refine requests). */
    private volatile int lodRenderStat = 0;
    private volatile int lodRequestStat = 0;

    /** Debug: re-draw chunk geometry as a wireframe overlay to inspect greedy meshing. */
    private boolean wireframe = false;

    /** Screen-space UI overlay pass, created once with the frame count. */
    private UiPass uiPass;
    /** UI geometry submitted for the current frame; may be null/empty. */
    private engine.helios.rendering.rendering.frame.UiDrawData uiData;

    private final ResourceManager resources;
    private final Path shaderCacheDirectory;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates a backend bound to the engine's addon resource manager and a
     * runtime shader-compilation cache directory.
     *
     * @param resources             the addon virtual filesystem, the source of
     *                              all shader SPIR-V and GLSL assets.
     * @param shaderCacheDirectory  the directory runtime-compiled SPIR-V is
     *                              cached under; the caller resolves this path
     *                              dynamically (e.g. an instance-scoped cache
     *                              subdirectory) per the file-system separation
     *                              directive &mdash; this class never hardcodes it.
     */
    public VulkanBackend(ResourceManager resources, Path shaderCacheDirectory) {
        this.resources = resources;
        this.shaderCacheDirectory = shaderCacheDirectory;
    }

    // ===============================================================
    // Lifecycle
    // ===============================================================

    @Override
    public void initialize(RenderEngineConfig config, RenderSurface surface) {
        this.config = config;
        this.surface = surface;

        this.presentVsync = config.vsync();
        this.instance = new VulkanInstance(config, surface);
        this.device = new VulkanDevice(instance);
        this.swapchain = new VulkanSwapchain(device, instance, surface, config, presentVsync);
        this.gBuffer = new GBuffer(device, swapchain.width(), swapchain.height());

        this.shaderSources = new ShaderSourceProvider(resources);
        this.shaderCompilerCache = new ShaderCompilerCache(shaderCacheDirectory);
        this.shaderModules = new VulkanShaderModules(device, shaderSources, shaderCompilerCache);

        /*
         * The bindless texture table and material storage buffer are independent
         * of the shader pack, so they are created once here. The geometry pipeline
         * (built later in useShaderPack) references their descriptor set layouts.
         */
        this.bindlessTextures = new BindlessTextureTable(device, resources);
        this.materialTable = new MaterialTable(device);
        this.bonePalette = new BonePaletteBuffer(device, config.framesInFlight());

        this.geometryArena = new GeometryArena(device, ARENA_MAX_VERTICES, ARENA_MAX_INDICES);

        /*
         * GPU occlusion culling. The compute pipelines and their buffers are
         * resolution-independent and built once; the Hi-Z pyramid is sized to the
         * swapchain and its descriptor bindings are (re)written whenever it is
         * created or recreated.
         */
        this.occlusionPipelines = new OcclusionPipelines(device, shaderModules);
        this.occlusionResources = new OcclusionResources(device, occlusionPipelines, config.framesInFlight());
        this.hiZPyramid = new HiZPyramid(device, swapchain.width(), swapchain.height());
        occlusionResources.refreshHiZBindings(hiZPyramid, gBuffer.depth().view());

        /*
         * GPU occlusion is on by default and can be disabled at launch with
         * -Dstrata.render.occlusion=false, so a device that mishandles the compute
         * or Hi-Z path can fall back to the direct draw without a rebuild.
         */
        this.occlusionEnabled = Boolean.parseBoolean(
                System.getProperty("strata.render.occlusion", "true"));
        LOG.info("GPU occlusion culling {}",
                occlusionEnabled ? "enabled" : "disabled");

        /*
         * The LOD octree is off by default; only when enabled do we build its
         * pipeline and allocate its buffers, so the default renderer is untouched.
         * The traversal samples the same Hi-Z pyramid as occlusion, so its bindings
         * are refreshed here and again on every swapchain recreation.
         */
        /*
         * LOD is OFF by default. The current (flat) LOD path replaces the whole
         * geometry pass and does not yet do Hi-Z occlusion, so it is strictly worse
         * than the occlusion renderer for play and stalls at large render distances.
         * Enable it deliberately for LOD bring-up with -Dstrata.render.lod=true.
         */
        this.lodEnabled = Boolean.parseBoolean(
                System.getProperty("strata.render.lod", "false"));
        if (lodEnabled) {
            this.nodeTraversalPipelines = new NodeTraversalPipelines(device, shaderModules);
            this.nodeTraversalResources = new NodeTraversalResources(
                    device, nodeTraversalPipelines, config.framesInFlight());
            nodeTraversalResources.refreshHiZBindings(hiZPyramid);
        }
        LOG.info("GPU LOD octree {} (enable with -Dstrata.render.lod=true)",
                lodEnabled ? "enabled" : "disabled");

        this.frames = new FrameSync[config.framesInFlight()];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = new FrameSync(device);
        }
        createRenderFinishedSemaphores();

        this.uiPass = new UiPass(device, config.framesInFlight());

        LOG.info("Vulkan deferred backend initialized ({} frames in flight)",
                config.framesInFlight());
    }

    @Override
    public void shutdown() {
        if (device == null) {
            return;
        }
        waitIdle();
        if (frameResources != null) {
            frameResources.destroy();
        }
        if (pipelines != null) {
            pipelines.destroy();
        }
        for (FrameSync frame : frames) {
            frame.destroy();
        }
        destroyRenderFinishedSemaphores();
        if (materialTable != null) {
            materialTable.destroy();
        }
        if (bonePalette != null) {
            bonePalette.destroy();
        }
        if (bindlessTextures != null) {
            bindlessTextures.destroy();
        }
        if (uiPass != null) {
            uiPass.destroy();
        }
        if (nodeTraversalResources != null) {
            nodeTraversalResources.destroy();
        }
        if (nodeTraversalPipelines != null) {
            nodeTraversalPipelines.destroy();
        }
        if (occlusionResources != null) {
            occlusionResources.destroy();
        }
        if (occlusionPipelines != null) {
            occlusionPipelines.destroy();
        }
        if (hiZPyramid != null) {
            hiZPyramid.destroy();
        }
        if (geometryArena != null) {
            geometryArena.destroy();
        }
        gBuffer.destroy();
        swapchain.destroy();
        device.destroy();
        instance.destroy();
        surface.destroy();
        if (shaderCompilerCache != null) {
            shaderCompilerCache.close();
        }
        LOG.info("Vulkan deferred backend torn down");
    }

    @Override
    public void waitIdle() {
        if (device != null) {
            vkDeviceWaitIdle(device.logical());
        }
    }

    // ===============================================================
    // Resources
    // ===============================================================

    @Override
    public GpuMesh uploadMesh(MeshData data) {
        return new VulkanMesh(device, data);
    }

    @Override
    public engine.helios.rendering.rendering.mesh.ArenaMesh uploadChunkGeometry(
            MeshData data,
            float minX, float minY, float minZ,
            float maxX, float maxY, float maxZ) {
        return geometryArena.upload(data, minX, minY, minZ, maxX, maxY, maxZ);
    }

    @Override
    public String chunkArenaStats() {
        return geometryArena != null ? geometryArena.stats() : "arena=null";
    }

    @Override
    public void beginChunkUploadFrame() {
        if (geometryArena != null) {
            geometryArena.beginFrame();
        }
    }

    @Override
    public String chunkUploadStats() {
        return geometryArena != null ? geometryArena.uploadStats() : "arena=null";
    }

    @Override
    public float chunkArenaPressure() {
        if (geometryArena == null) {
            return 0.0f;
        }
        return Math.max(geometryArena.vertexUsage(), geometryArena.indexUsage());
    }

    @Override
    public String occlusionDrawStats() {
        if (!occlusionEnabled) {
            return "occl=off";
        }
        return String.format("occl[p1=%d p2=%d gpuDrawn=%d]",
                occlusionPhase1, occlusionPhase2, occlusionPhase1 + occlusionPhase2);
    }

    @Override
    public void flushChunkUploads() {
        if (geometryArena != null) {
            geometryArena.flushUploads();
        }
    }

    @Override
    public boolean isChunkSlotVisible(int slotId) {
        if (!occlusionEnabled || occlusionResources == null || slotId < 0) {
            return true;
        }
        return occlusionResources.isVisible(currentFrame, slotId);
    }

    // ===============================================================
    // LOD Node Traversal
    // ===============================================================

    @Override
    public boolean isLodActive() {
        return lodEnabled && nodeTraversalResources != null;
    }

    @Override
    public void syncLodNodes(java.nio.ByteBuffer nodeMirror, int nodeCount) {
        if (nodeTraversalResources != null) {
            nodeTraversalResources.syncNodes(currentFrame, nodeMirror, nodeCount);
        }
    }

    @Override
    public void setLodDrawParams(int geometryId, int indexCount, int firstIndex, int vertexOffset) {
        if (nodeTraversalResources != null) {
            nodeTraversalResources.setDrawParams(currentFrame, geometryId,
                    indexCount, firstIndex, vertexOffset);
        }
    }

    @Override
    public void clearLodDrawParams(int geometryId) {
        if (nodeTraversalResources != null) {
            nodeTraversalResources.clearDrawParams(currentFrame, geometryId);
        }
    }

    @Override
    public void seedLodTraversal(int[] rootNodeIds, int count) {
        if (nodeTraversalResources != null) {
            nodeTraversalResources.writeSeed(currentFrame, rootNodeIds, count);
        }
    }

    @Override
    public String lodStats() {
        if (!isLodActive()) {
            return "lod=off";
        }
        return String.format("lod[render=%d req=%d]", lodRenderStat, lodRequestStat);
    }

    @Override
    public void useShaderPack(ShaderPack pack) {
        if (pack == null) {
            throw new RenderInitException(
                    "Cannot activate a null shader pack");
        }
        /*
         * Validate that every stage named by the pack can be streamed before
         * committing, so a broken pack fails fast at activation rather than
         * mid-frame. Actual pipeline objects are (re)built lazily against these
         * validated sources by the pass recorders.
         */
        /*
         * Re-resolve which mounted pack owns the shader pipeline (pack-level
         * override) before validating, so activation and hot-swap both pick up
         * the current winning pack.
         */
        shaderSources.refreshActivePack();
        validatePackAvailable(pack);
        this.activePack = pack;

        /*
         * Rebuild the deferred pipelines against the newly-activated pack. The
         * graphics pipelines bake in the compiled shader modules, so a pack
         * change (initial activation or hot-swap) requires recreating them and
         * the descriptor resources that bind them. Wait for the device to be idle
         * so no in-flight frame still references the outgoing pipelines.
         */
        waitIdle();
        rebuildDeferredPipeline(pack);

        LOG.info("Active shader pack set to '{}'", pack.name());
    }

    /**
     * Builds (or rebuilds) the deferred pipelines and per-frame descriptor
     * resources for the given pack, destroying any previous set first.
     *
     * @param pack the validated, active shader pack.
     */
    private void rebuildDeferredPipeline(ShaderPack pack) {
        if (frameResources != null) {
            frameResources.destroy();
            frameResources = null;
        }
        if (pipelines != null) {
            pipelines.destroy();
            pipelines = null;
        }
        this.pipelines = new DeferredPipelines(device, shaderModules, pack, swapchain.format(),
                bindlessTextures.descriptorSetLayout(), materialTable.descriptorSetLayout(),
                bonePalette.descriptorSetLayout());
        this.frameResources = new DeferredFrameResources(
                device, pipelines, gBuffer, config.framesInFlight());
    }

    // ===============================================================
    // Bindless Textures & Materials
    // ===============================================================

    /**
     * Resolves a texture identifier to its bindless slot, loading the PNG from
     * the addon virtual filesystem on first request and falling back to the
     * missing-texture slot when it cannot be found or decoded.
     *
     * @param textureId the texture identifier (resolved under {@code textures/}).
     * @return the bindless slot index to store in a material record.
     */
    public int resolveTexture(Identifier textureId) {
        return bindlessTextures.resolve(textureId);
    }

    /**
     * Uploads the baked material records into the global material storage buffer.
     *
     * @param packed a buffer of {@code count} records laid out to match the
     *               shader's material struct (48 bytes each).
     * @param count  the number of material records.
     */
    public void uploadMaterials(ByteBuffer packed, int count) {
        materialTable.upload(packed, count);
    }

    private void validatePackAvailable(ShaderPack pack) {
        requireSpirv(pack, pack.geometry().vertex(),
                ShaderStage.VERTEX, "geometry");
        requireSpirv(pack, pack.geometry().fragment(),
                ShaderStage.FRAGMENT, "geometry");
        requireSpirv(pack, pack.lighting().fragment(),
                ShaderStage.FRAGMENT, "lighting");
        requireSpirv(pack, pack.present().fragment(),
                ShaderStage.FRAGMENT, "present");
    }

    private void requireSpirv(ShaderPack pack,
                              Identifier id,
                              ShaderStage stage,
                              String slot) {
        if (!shaderSources.hasSource(id, stage)) {
            throw new RenderInitException(
                    "Shader pack '" + pack.name() + "' is missing "
                            + slot + " " + stage + " source for " + id
                            + "; ship either shaders/<ns>/" + id.getPath() + stage.suffix()
                            + " (compiled at runtime and cached) or shaders/<ns>/"
                            + id.getPath() + stage.suffix() + ".spv (precompiled)");
        }
    }

    // ===============================================================
    // Frame
    // ===============================================================

    @Override
    public void renderFrame(Camera camera,
                            SceneLighting lighting,
                            float deltaSeconds,
                            float partialTicks,
                            GeometrySubmitter submitter) {
        if (activePack == null) {
            throw new RenderInitException(
                    "renderFrame called before a shader pack was activated; "
                            + "call useShaderPack(ShaderPack.DEFAULT) during load");
        }

        FrameSync frame = frames[currentFrame];

        try (MemoryStack stack = stackPush()) {
            vkWaitForFences(device.logical(), stack.longs(frame.inFlightFence()),
                    true, Long.MAX_VALUE);

            IntBuffer pImageIndex = stack.mallocInt(1);
            int acquire = vkAcquireNextImageKHR(device.logical(), swapchain.handle(),
                    Long.MAX_VALUE, frame.imageAvailable(), VK_NULL_HANDLE,
                    pImageIndex);

            if (acquire == VK_ERROR_OUT_OF_DATE_KHR) {
                recreateSwapchain();
                return;
            }
            if (acquire != VK_SUCCESS && acquire != VK_SUBOPTIMAL_KHR) {
                check(acquire, "Acquiring the next swapchain image");
            }

            int imageIndex = pImageIndex.get(0);
            vkResetFences(device.logical(), stack.longs(frame.inFlightFence()));

            /*
             * The in-flight fence for this frame slot has signalled, so its last
             * occlusion count readback is complete and safe to read. Cache the
             * actual post-occlusion GPU draw counts so they can be surfaced in the
             * chunk renderer's diagnostic line (its "drawn" is the pre-occlusion
             * submit count and cannot show what the GPU culled).
             */
            if (occlusionEnabled && occlusionResources != null) {
                occlusionPhase1 = occlusionResources.phase1Count(currentFrame);
                occlusionPhase2 = occlusionResources.phase2Count(currentFrame);
            }
            if (lodEnabled && nodeTraversalResources != null) {
                lodRenderStat = nodeTraversalResources.renderCount(currentFrame);
                lodRequestStat = nodeTraversalResources.requestCount(currentFrame);
            }

            /*
             * Build the API-agnostic frame context and hand geometry submission
             * back to Strata Core. The command-buffer handle is carried opaquely
             * so game code never issues a raw Vulkan call against it.
             */
            drawList.reset();
            FrameContext ctx = new FrameContext(
                    currentFrame, imageIndex, frame.commandBuffer().address(),
                    camera, lighting, deltaSeconds, partialTicks);
            submitter.submit(ctx, drawList);

            recordDeferredFrame(frame, imageIndex, camera, lighting);
            submitAndPresent(frame, imageIndex, stack);
        }

        currentFrame = (currentFrame + 1) % frames.length;

        if (surface.pollResized()) {
            recreateSwapchain();
        }
    }

    // ===============================================================
    // Deferred Recording
    // ===============================================================

    /**
     * Records the geometry, lighting, and present phases into the frame's
     * command buffer by delegating to {@link DeferredPasses}.
     *
     * <p>The phase ordering realizes the deferred design: the geometry pass fills
     * {@link GBuffer} from {@link #drawList}, a fullscreen lighting pass consumes
     * those attachments into the HDR target under the active {@link ShaderPack},
     * and the present pass tonemaps into the acquired swapchain image. All image
     * layout transitions between phases, and the final transition to
     * {@code PRESENT_SRC_KHR}, are issued inside the recorder.
     *
     * @param frame      the active frame's sync/command objects.
     * @param imageIndex the acquired swapchain image index to present.
     * @param camera     the frame camera.
     * @param lighting   the frame lighting environment.
     */
    private void recordDeferredFrame(FrameSync frame, int imageIndex,
                                     Camera camera, SceneLighting lighting) {
        if (pipelines == null || frameResources == null) {
            throw new RenderInitException(
                    "renderFrame called before a shader pack was activated; "
                            + "call useShaderPack before the first frame");
        }
        VkCommandBuffer cmd = frame.commandBuffer();
        try (MemoryStack stack = stackPush()) {
            vkResetCommandBuffer(cmd, 0);
            VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO);
            check(vkBeginCommandBuffer(cmd, begin), "Beginning the frame command buffer");

            long arenaVertexBuffer = geometryArena != null ? geometryArena.vertexBuffer() : VK_NULL_HANDLE;
            long arenaIndexBuffer = geometryArena != null ? geometryArena.indexBuffer() : VK_NULL_HANDLE;
            OcclusionContext occlusion = new OcclusionContext(
                    occlusionPipelines, occlusionResources, hiZPyramid, occlusionEnabled);
            LodContext lod = new LodContext(
                    nodeTraversalPipelines, nodeTraversalResources, hiZPyramid, lodEnabled);
            bonePalette.upload(currentFrame, drawList.bones());
            DeferredPasses.record(cmd, gBuffer, swapchain, imageIndex, currentFrame,
                    pipelines, frameResources, drawList, arenaVertexBuffer, arenaIndexBuffer,
                    camera, lighting,
                    bindlessTextures.descriptorSet(), materialTable.descriptorSet(),
                    bonePalette.descriptorSet(currentFrame),
                    occlusion, lod, wireframe, uiPass, uiData);

            check(vkEndCommandBuffer(cmd), "Ending the frame command buffer");
        }
    }

    @Override
    public void submitUi(engine.helios.rendering.rendering.frame.UiDrawData uiData) {
        this.uiData = uiData;
    }

    @Override
    public void setVsync(boolean vsync) {
        if (vsync == presentVsync) {
            return;
        }
        this.presentVsync = vsync;
        /*
         * The present mode is baked into the swapchain, so switching V-Sync means
         * rebuilding it (and everything sized to it). This reuses the same path the
         * backend uses on a surface resize.
         */
        recreateSwapchain();
        LOG.info("V-Sync {}", vsync ? "enabled (FIFO)" : "disabled (mailbox/immediate)");
    }

    @Override
    public void setWireframe(boolean wireframe) {
        this.wireframe = wireframe;
        LOG.info("Wireframe overlay {}", wireframe ? "enabled" : "disabled");
    }

    @Override
    public boolean isWireframe() {
        return wireframe;
    }

    private void submitAndPresent(FrameSync frame, int imageIndex, MemoryStack stack) {
        long renderFinished = renderFinishedPerImage[imageIndex];

        VkSubmitInfo submit = VkSubmitInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                .waitSemaphoreCount(1)
                .pWaitSemaphores(stack.longs(frame.imageAvailable()))
                .pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT))
                .pCommandBuffers(stack.pointers(frame.commandBuffer()))
                .pSignalSemaphores(stack.longs(renderFinished));

        check(vkQueueSubmit(device.graphicsQueue(), submit, frame.inFlightFence()),
                "Submitting the frame command buffer");

        VkPresentInfoKHR present = VkPresentInfoKHR.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_PRESENT_INFO_KHR)
                .pWaitSemaphores(stack.longs(renderFinished))
                .swapchainCount(1)
                .pSwapchains(stack.longs(swapchain.handle()))
                .pImageIndices(stack.ints(imageIndex));

        int result = vkQueuePresentKHR(device.presentQueue(), present);
        if (result == VK_ERROR_OUT_OF_DATE_KHR || result == VK_SUBOPTIMAL_KHR) {
            recreateSwapchain();
        } else if (result != VK_SUCCESS) {
            check(result, "Presenting the swapchain image");
        }
    }

    // ===============================================================
    // Per-Image Present Semaphores
    // ===============================================================

    /**
     * Creates one render-finished semaphore per swapchain image. Called on
     * initialization and after every swapchain recreation, since the image count
     * can change.
     */
    private void createRenderFinishedSemaphores() {
        int count = swapchain.imageCount();
        this.renderFinishedPerImage = new long[count];
        try (MemoryStack stack = stackPush()) {
            VkSemaphoreCreateInfo semInfo = VkSemaphoreCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
            LongBuffer p = stack.mallocLong(1);
            for (int i = 0; i < count; i++) {
                check(vkCreateSemaphore(device.logical(), semInfo, null, p),
                        "Creating per-image render-finished semaphore");
                renderFinishedPerImage[i] = p.get(0);
            }
        }
    }

    /**
     * Destroys the per-image render-finished semaphores. Called on shutdown and
     * before each swapchain recreation.
     */
    private void destroyRenderFinishedSemaphores() {
        if (renderFinishedPerImage == null) {
            return;
        }
        for (long semaphore : renderFinishedPerImage) {
            vkDestroySemaphore(device.logical(), semaphore, null);
        }
        this.renderFinishedPerImage = null;
    }

    // ===============================================================
    // Swapchain Recreation
    // ===============================================================

    /**
     * Rebuilds the swapchain and everything sized to it after a resize or
     * out-of-date signal, parking first if the window is minimized.
     */
    private void recreateSwapchain() {
        surface.awaitRestored();
        waitIdle();

        destroyRenderFinishedSemaphores();
        gBuffer.destroy();
        if (hiZPyramid != null) {
            hiZPyramid.destroy();
        }
        swapchain.destroy();

        swapchain = new VulkanSwapchain(device, instance, surface, config, presentVsync);
        gBuffer = new GBuffer(device, swapchain.width(), swapchain.height());
        hiZPyramid = new HiZPyramid(device, swapchain.width(), swapchain.height());
        createRenderFinishedSemaphores();

        /*
         * The G-buffer's image views changed, so the lighting and present
         * descriptor sets that sample them must be rewritten to point at the new
         * views. The pipelines themselves are format-compatible and need no
         * rebuild.
         */
        if (frameResources != null) {
            frameResources.refreshGBufferBindings(gBuffer);
        }

        /*
         * The Hi-Z pyramid and the G-buffer depth view were both recreated, so the
         * occlusion descriptor sets that reference them must be rewritten. The
         * occlusion buffers and pipelines are resolution-independent and persist.
         */
        if (occlusionResources != null) {
            occlusionResources.refreshHiZBindings(hiZPyramid, gBuffer.depth().view());
        }
        if (nodeTraversalResources != null) {
            nodeTraversalResources.refreshHiZBindings(hiZPyramid);
        }

        LOG.info("Swapchain and G-buffer recreated at {}x{}",
                swapchain.width(), swapchain.height());
    }
}
