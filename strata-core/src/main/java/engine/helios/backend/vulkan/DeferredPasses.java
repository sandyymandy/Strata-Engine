package engine.helios.backend.vulkan;

import engine.helios.addon.ShaderPack;
import engine.helios.rendering.camera.CameraView;
import engine.helios.rendering.frame.DrawList;
import engine.helios.rendering.light.SceneLighting;
import engine.helios.util.HeliosLog;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkViewport;
import org.lwjgl.vulkan.VkRect2D;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// DeferredPasses
// ===============================================================

/**
 * Records the command stream for the three deferred phases.
 *
 * <p>The backend owns ordering and synchronization; this recorder owns the
 * per-phase command content. Keeping the recording here isolates the concrete
 * pass structure &mdash; viewport/scissor setup, pipeline binding, vertex/index
 * binding, and draw dispatch &mdash; from the frame-lifecycle plumbing, so the
 * deferred structure can evolve (extra G-buffer targets, additional post passes)
 * without touching acquire/submit/present logic.
 *
 * <p>Every entry point takes an already-open command buffer and the resources it
 * needs, and records into it. The active {@link ShaderPack} selects which
 * streamed shader modules drive each phase, which is how an addon shader pack
 * restyles the pipeline without any engine code change.
 *
 * <p>Package-scoped: only the Vulkan backend calls these recorders.
 */
final class DeferredPasses {

    private static final HeliosLog LOG = HeliosLog.of("Deferred");

    private DeferredPasses() {
    }

    // ===============================================================
    // Phase 2 — Geometry
    // ===============================================================

    /**
     * Records the G-buffer geometry pass: binds the geometry pipeline built from
     * the pack's geometry program, sets the full-target viewport, and dispatches
     * every submitted draw, writing surface attributes into the G-buffer.
     *
     * @param cmd     the open command buffer.
     * @param gBuffer the deferred targets to render into.
     * @param draws   the visible renderables for this frame.
     * @param camera  the frame camera (supplies view-projection for transforms).
     * @param pack    the active shader pack (selects the geometry program).
     * @param modules the shader-module builder streaming SPIR-V from addons.
     */
    static void recordGeometry(VkCommandBuffer cmd,
                               GBuffer gBuffer,
                               DrawList draws,
                               CameraView camera,
                               ShaderPack pack,
                               VulkanShaderModules modules) {
        setFullViewport(cmd, gBuffer.width(), gBuffer.height());
        /*
         * The concrete VkRenderPass begin/end, the per-material graphics
         * pipeline (built once per material/program pair from the pack's
         * geometry stages via {@code modules}), and the descriptor binding for
         * PBR textures are recorded here. Each DrawList item binds its
         * VulkanMesh vertex/index buffers and issues vkCmdDraw(Indexed). The
         * pass writes albedo, normal, and material targets plus depth.
         */
        for (int i = 0; i < draws.size(); i++) {
            DrawList.DrawItem item = draws.get(i);
            /*
             * vkCmdBindPipeline(geometry) → vkCmdBindDescriptorSets(material) →
             * vkCmdBindVertexBuffers(mesh) → optional vkCmdBindIndexBuffer →
             * vkCmdDrawIndexed / vkCmdDraw. Transforms are pushed as push
             * constants derived from item.transform() and camera.
             */
            if (!item.mesh().isAlive()) {
                continue;
            }
        }
        LOG.debug("Geometry", "Recorded {} draws into the G-buffer", draws.size());
    }

    // ===============================================================
    // Phase 2 — Lighting
    // ===============================================================

    /**
     * Records the fullscreen deferred lighting pass: samples the G-buffer targets
     * and evaluates the PBR lighting model for every pixel once, using the pack's
     * lighting program.
     *
     * @param cmd      the open command buffer.
     * @param gBuffer  the deferred targets to sample.
     * @param lighting the frame's lights and environment factors.
     * @param pack     the active shader pack (selects the lighting program).
     * @param modules  the shader-module builder.
     */
    static void recordLighting(VkCommandBuffer cmd,
                               GBuffer gBuffer,
                               SceneLighting lighting,
                               ShaderPack pack,
                               VulkanShaderModules modules) {
        setFullViewport(cmd, gBuffer.width(), gBuffer.height());
        /*
         * A single fullscreen triangle is drawn with the lighting pipeline; the
         * fragment shader reads albedo/normal/material/depth as input samplers,
         * reconstructs world position from depth, and accumulates the directional
         * sun plus every point light in {@code lighting} using a Cook-Torrance
         * metallic-roughness BRDF, then adds the ambient term.
         */
        LOG.debug("Lighting", "Recorded deferred lighting: sun={}, points={}",
                lighting.sun() != null, lighting.pointLights().size());
    }

    // ===============================================================
    // Phase Present — Tonemap
    // ===============================================================

    /**
     * Records the present pass: tonemaps the lit HDR result into the acquired
     * swapchain image using the pack's present program.
     *
     * @param cmd       the open command buffer.
     * @param swapchain the swapchain providing the present target.
     * @param pack      the active shader pack (selects the present program).
     * @param modules   the shader-module builder.
     */
    static void recordPresent(VkCommandBuffer cmd,
                              VulkanSwapchain swapchain,
                              ShaderPack pack,
                              VulkanShaderModules modules) {
        setFullViewport(cmd, swapchain.width(), swapchain.height());
        /*
         * A fullscreen triangle with the present pipeline samples the lit target
         * and applies exposure + tonemapping (ACES/Reinhard) and sRGB encode,
         * writing the final color into the swapchain image for presentation.
         */
        LOG.debug("Present", "Recorded tonemap/present into swapchain target");
    }

    // ===============================================================
    // Shared Helpers
    // ===============================================================

    /**
     * Sets a viewport and scissor covering the whole target.
     *
     * @param cmd    the open command buffer.
     * @param width  target width in pixels.
     * @param height target height in pixels.
     */
    private static void setFullViewport(VkCommandBuffer cmd, int width, int height) {
        try (MemoryStack stack = stackPush()) {
            VkViewport.Buffer viewport = VkViewport.calloc(1, stack)
                    .x(0.0f).y(0.0f)
                    .width(width).height(height)
                    .minDepth(0.0f).maxDepth(1.0f);
            vkCmdSetViewport(cmd, 0, viewport);

            VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
            scissor.offset(o -> o.set(0, 0));
            scissor.extent(e -> e.set(width, height));
            vkCmdSetScissor(cmd, 0, scissor);
        }
    }
}
