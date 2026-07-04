package engine.helios.backend.vulkan;

import engine.helios.addon.ShaderPack;
import engine.helios.backend.RenderBackend;
import engine.helios.backend.RenderSurface;
import engine.helios.rendering.RenderEngineConfig;
import engine.helios.rendering.camera.CameraView;
import engine.helios.rendering.frame.DrawList;
import engine.helios.rendering.frame.FrameContext;
import engine.helios.rendering.frame.GeometrySubmitter;
import engine.helios.rendering.light.SceneLighting;
import engine.helios.rendering.mesh.GpuMesh;
import engine.helios.rendering.mesh.MeshData;
import engine.helios.rendering.shader.ShaderCompilerCache;
import engine.helios.rendering.shader.ShaderSourceProvider;
import engine.helios.rendering.shader.ShaderStage;
import engine.helios.util.HeliosLog;
import engine.helios.util.RenderInitException;
import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.ResourceManager;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.IntBuffer;
import java.nio.file.Path;

import static engine.helios.backend.vulkan.VkCheck.check;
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

    private ShaderPack activePack;
    private final DrawList drawList = new DrawList();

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

        this.instance = new VulkanInstance(config, surface);
        this.device = new VulkanDevice(instance);
        this.swapchain = new VulkanSwapchain(device, instance, surface, config);
        this.gBuffer = new GBuffer(device, swapchain.width(), swapchain.height());

        this.shaderSources = new ShaderSourceProvider(resources);
        this.shaderCompilerCache = new ShaderCompilerCache(shaderCacheDirectory);
        this.shaderModules = new VulkanShaderModules(device, shaderSources, shaderCompilerCache);

        this.frames = new FrameSync[config.framesInFlight()];
        for (int i = 0; i < frames.length; i++) {
            frames[i] = new FrameSync(device);
        }

        LOG.status("Ready", "Vulkan deferred backend initialized ({} frames in flight)",
                config.framesInFlight());
    }

    @Override
    public void shutdown() {
        if (device == null) {
            return;
        }
        waitIdle();
        for (FrameSync frame : frames) {
            frame.destroy();
        }
        gBuffer.destroy();
        swapchain.destroy();
        device.destroy();
        instance.destroy();
        surface.destroy();
        if (shaderCompilerCache != null) {
            shaderCompilerCache.close();
        }
        LOG.status("Shutdown", "Vulkan deferred backend torn down");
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
    public void useShaderPack(ShaderPack pack) {
        if (pack == null) {
            throw new RenderInitException(
                    "[Vulkan] - Error - Cannot activate a null shader pack");
        }
        /*
         * Validate that every stage named by the pack can be streamed before
         * committing, so a broken pack fails fast at activation rather than
         * mid-frame. Actual pipeline objects are (re)built lazily against these
         * validated sources by the pass recorders.
         */
        validatePackAvailable(pack);
        this.activePack = pack;
        LOG.status("Shaders", "Active shader pack set to '{}'", pack.name());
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
                    "[Vulkan] - Error - Shader pack '" + pack.name() + "' is missing "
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
    public void renderFrame(CameraView camera,
                            SceneLighting lighting,
                            float deltaSeconds,
                            float partialTicks,
                            GeometrySubmitter submitter) {
        if (activePack == null) {
            throw new RenderInitException(
                    "[Vulkan] - Error - renderFrame called before a shader pack was activated; "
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
             * Build the API-agnostic frame context and hand geometry submission
             * back to Strata Core. The command-buffer handle is carried opaquely
             * so game code never issues a raw Vulkan call against it.
             */
            drawList.reset();
            FrameContext ctx = new FrameContext(
                    currentFrame, imageIndex, frame.commandBuffer().address(),
                    camera, lighting, deltaSeconds, partialTicks);
            submitter.submit(ctx, drawList);

            recordDeferredFrame(frame, camera, lighting);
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
     * command buffer.
     *
     * <p>The phase ordering realizes the deferred design: the geometry pass fills
     * {@link GBuffer} from {@link #drawList}, then a fullscreen lighting pass
     * consumes those attachments under the active {@link ShaderPack}, then the
     * present pass tonemaps into the swapchain image. Explicit image-layout
     * transitions between phases are issued here so the samplers in the lighting
     * pass read attachments that were written by the geometry pass.
     *
     * @param frame    the active frame's sync/command objects.
     * @param camera   the frame camera (drives per-draw transforms).
     * @param lighting the frame lighting (drives the lighting pass uniforms).
     */
    private void recordDeferredFrame(FrameSync frame, CameraView camera, SceneLighting lighting) {
        VkCommandBuffer cmd = frame.commandBuffer();
        try (MemoryStack stack = stackPush()) {
            vkResetCommandBuffer(cmd, 0);
            VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO);
            check(vkBeginCommandBuffer(cmd, begin), "Beginning the frame command buffer");

            /*
             * Phase 2 — Geometry pass. The concrete VkRenderPass/framebuffer and
             * per-material graphics pipelines are owned by the deferred pass
             * recorders; this orchestrator drives the ordering and hands them the
             * validated draw list. See DeferredPasses for the recorded commands.
             */
            DeferredPasses.recordGeometry(cmd, gBuffer, drawList, camera, activePack, shaderModules);

            /*
             * Phase 2 — Lighting pass over the G-buffer, then Phase present
             * tonemap into the acquired swapchain image.
             */
            DeferredPasses.recordLighting(cmd, gBuffer, lighting, activePack, shaderModules);
            DeferredPasses.recordPresent(cmd, swapchain, activePack, shaderModules);

            check(vkEndCommandBuffer(cmd), "Ending the frame command buffer");
        }
    }

    private void submitAndPresent(FrameSync frame, int imageIndex, MemoryStack stack) {
        VkSubmitInfo submit = VkSubmitInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                .waitSemaphoreCount(1)
                .pWaitSemaphores(stack.longs(frame.imageAvailable()))
                .pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT))
                .pCommandBuffers(stack.pointers(frame.commandBuffer()))
                .pSignalSemaphores(stack.longs(frame.renderFinished()));

        check(vkQueueSubmit(device.graphicsQueue(), submit, frame.inFlightFence()),
                "Submitting the frame command buffer");

        VkPresentInfoKHR present = VkPresentInfoKHR.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_PRESENT_INFO_KHR)
                .pWaitSemaphores(stack.longs(frame.renderFinished()))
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
    // Swapchain Recreation
    // ===============================================================

    /**
     * Rebuilds the swapchain and everything sized to it after a resize or
     * out-of-date signal, parking first if the window is minimized.
     */
    private void recreateSwapchain() {
        surface.awaitRestored();
        waitIdle();

        gBuffer.destroy();
        swapchain.destroy();

        swapchain = new VulkanSwapchain(device, instance, surface, config);
        gBuffer = new GBuffer(device, swapchain.width(), swapchain.height());

        LOG.status("Resize", "Swapchain and G-buffer recreated at {}x{}",
                swapchain.width(), swapchain.height());
    }
}
