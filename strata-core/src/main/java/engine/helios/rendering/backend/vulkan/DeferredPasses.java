package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.rendering.frame.DrawList;
import engine.helios.rendering.rendering.light.SceneLighting;
import engine.helios.rendering.rendering.mesh.ArenaMesh;
import engine.helios.rendering.rendering.mesh.GpuMesh;
import engine.strata.core.client.frontend.render.Camera;
import engine.strata.core.util.Vec3d;
import engine.strata.core.util.Vec3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK13.*;

// ===============================================================
// DeferredPasses
// ===============================================================

/**
 * Records the three deferred phases into a command buffer using dynamic
 * rendering: geometry into the G-buffer, lighting into the HDR target, and
 * present/tonemap into the swapchain image.
 *
 * <p>Each phase brackets its draws with {@code vkCmdBeginRendering} /
 * {@code vkCmdEndRendering} and the image-layout barriers required to move
 * attachments between colour-write and shader-read states, since dynamic
 * rendering has no render pass to perform those transitions implicitly. All
 * per-frame uniform data (camera view-projection, lighting environment) is
 * written into the mapped uniform buffers here, and per-draw model and material
 * data is delivered as push constants. Package-scoped to the Vulkan backend.
 */
final class DeferredPasses {

    /**
     * Shared identity model for arena-batched chunk geometry, whose vertices are
     * already world-space, so a single push replaces the per-chunk model matrix.
     */
    private static final Matrix4f IDENTITY = new Matrix4f();

    private DeferredPasses() {
    }

    // ===============================================================
    // Frame Recording
    // ===============================================================

    /**
     * Records the complete deferred frame: geometry, lighting, and present.
     *
     * @param cmd            the open command buffer.
     * @param gBuffer        the G-buffer and HDR target set.
     * @param swapchain      the swapchain (for the present target and extent).
     * @param imageIndex     the acquired swapchain image index.
     * @param frameIndex     the frame-in-flight index (selects per-frame UBOs/sets).
     * @param pipelines      the deferred pipelines and layouts.
     * @param resources      the descriptor sets and mapped uniform buffers.
     * @param drawList       the geometry to render this frame.
     * @param camera         the frame camera.
     * @param lighting       the frame lighting environment.
     */
    static void record(VkCommandBuffer cmd,
                       GBuffer gBuffer,
                       VulkanSwapchain swapchain,
                       int imageIndex,
                       int frameIndex,
                       DeferredPipelines pipelines,
                       DeferredFrameResources resources,
                       DrawList drawList,
                       long arenaVertexBuffer,
                       long arenaIndexBuffer,
                       Camera camera,
                       SceneLighting lighting,
                       long bindlessSet,
                       long materialSet,
                       UiPass uiPass,
                       engine.helios.rendering.rendering.frame.UiDrawData uiData) {
        int width = gBuffer.width();
        int height = gBuffer.height();

        writeCameraUniform(resources.cameraBuffer(frameIndex), camera);
        writeLightingUniform(resources.lightingBuffer(frameIndex), camera, lighting);

        recordGeometry(cmd, gBuffer, width, height, frameIndex, pipelines, resources,
                drawList, arenaVertexBuffer, arenaIndexBuffer, bindlessSet, materialSet);
        recordLighting(cmd, gBuffer, width, height, frameIndex, pipelines, resources);
        recordPresent(cmd, gBuffer, swapchain, imageIndex, width, height, pipelines, resources,
                lighting, uiPass, uiData, frameIndex, bindlessSet);
    }

    // ===============================================================
    // Geometry Pass
    // ===============================================================

    /**
     * Transitions the G-buffer colour and depth targets to attachment layouts,
     * binds the camera, bindless-texture, and material sets, and renders the draw
     * list into the G-buffer. Each draw pushes only its model matrix; material
     * data is looked up per vertex through the bound material storage buffer.
     */
    private static void recordGeometry(VkCommandBuffer cmd, GBuffer gBuffer,
                                       int width, int height, int frameIndex,
                                       DeferredPipelines pipelines,
                                       DeferredFrameResources resources,
                                       DrawList drawList,
                                       long arenaVertexBuffer,
                                       long arenaIndexBuffer,
                                       long bindlessSet,
                                       long materialSet) {
        GBuffer.Attachment albedo = gBuffer.albedo();
        GBuffer.Attachment normal = gBuffer.normal();
        GBuffer.Attachment material = gBuffer.material();
        GBuffer.Attachment depth = gBuffer.depth();

        transitionColorToAttachment(cmd, albedo.image());
        transitionColorToAttachment(cmd, normal.image());
        transitionColorToAttachment(cmd, material.image());
        VulkanBarriers.transition(cmd, depth.image(), VK_IMAGE_ASPECT_DEPTH_BIT,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL,
                VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT,
                VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);

        try (MemoryStack stack = stackPush()) {
            VkRenderingAttachmentInfo.Buffer colors = VkRenderingAttachmentInfo.calloc(3, stack);
            colorAttachment(colors.get(0), albedo.view(), stack, 0.0f, 0.0f, 0.0f, 0.0f);
            colorAttachment(colors.get(1), normal.view(), stack, 0.0f, 0.0f, 0.0f, 0.0f);
            colorAttachment(colors.get(2), material.view(), stack, 0.0f, 0.0f, 0.0f, 0.0f);

            VkRenderingAttachmentInfo depthAttachment = VkRenderingAttachmentInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                    .imageView(depth.view())
                    .imageLayout(VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            depthAttachment.clearValue().depthStencil().set(1.0f, 0);

            beginRendering(cmd, stack, width, height, colors, depthAttachment);
            setViewportScissor(cmd, stack, width, height);

            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines.geometryPipeline());
            /*
             * Bind all three geometry sets at once: set 0 camera UBO (per frame),
             * set 1 the bindless texture array, set 2 the material storage buffer.
             * The latter two are global and identical every draw, so binding them
             * here rather than per draw keeps the inner loop to a push + draw.
             */
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                    pipelines.geometryPipelineLayout(), 0,
                    stack.longs(resources.geometrySet(frameIndex), bindlessSet, materialSet), null);

            /*
             * Reusable per-draw scratch, allocated ONCE from this frame's stack
             * rather than per draw. The previous code allocated a 64-byte matrix
             * plus two handle buffers from the enclosing stack frame on every
             * iteration; because a MemoryStack frame is only freed when it is
             * popped, a large visible set (e.g. deep underground, hundreds of
             * chunks in frustum) exhausted the fixed ~64 KB stack and threw
             * "Out of stack space". The draw loop is now O(1) in stack memory and
             * immune to draw count. Vulkan copies push-constant bytes and reads
             * the bind arrays synchronously, so a single reused buffer per kind is
             * safe across all draws.
             */
            ByteBuffer modelScratch = stack.malloc(64);
            LongBuffer vertexScratch = stack.mallocLong(1);
            LongBuffer offsetScratch = stack.mallocLong(1).put(0, 0L);

            long geometryLayout = pipelines.geometryPipelineLayout();

            /*
             * Batched chunk geometry (Phase 2a): the whole visible chunk set lives
             * in the shared geometry arena and is drawn with ONE indexed indirect
             * call. Per-chunk command records are written into this frame's mapped
             * indirect buffer, the arena's vertex+index buffers are bound once, and
             * a single identity model is pushed because chunk vertices are already
             * world-space. This replaces what used to be one bind + push + draw per
             * chunk, so the geometry pass no longer scales its CPU cost or its
             * buffer-bind count with the number of visible chunks.
             */
            int batchedCount = drawList.batchedSize();
            if (batchedCount > 0 && arenaVertexBuffer != VK_NULL_HANDLE
                    && arenaIndexBuffer != VK_NULL_HANDLE) {
                int draws = Math.min(batchedCount, DeferredFrameResources.MAX_INDIRECT_DRAWS);
                ByteBuffer indirect = resources.indirectBuffer(frameIndex).mapped();
                indirect.clear();
                for (int i = 0; i < draws; i++) {
                    ArenaMesh m = drawList.batched(i);
                    indirect.putInt(m.indexCount());    // indexCount
                    indirect.putInt(1);                 // instanceCount
                    indirect.putInt(m.firstIndex());    // firstIndex
                    indirect.putInt(m.vertexOffset());  // vertexOffset
                    indirect.putInt(0);                 // firstInstance
                }

                pushModelMatrix(cmd, geometryLayout, IDENTITY, modelScratch);
                vertexScratch.put(0, arenaVertexBuffer);
                vkCmdBindVertexBuffers(cmd, 0, vertexScratch, offsetScratch);
                vkCmdBindIndexBuffer(cmd, arenaIndexBuffer, 0, VK_INDEX_TYPE_UINT32);
                vkCmdDrawIndexedIndirect(cmd, resources.indirectBuffer(frameIndex).handle(),
                        0L, draws, DeferredFrameResources.INDIRECT_CMD_SIZE);
            }

            /*
             * Remaining per-mesh geometry (e.g. debug wireframes) keeps the direct
             * path: its meshes own standalone buffers and carry their own model
             * transform. This loop is small and, since the crash-class fix, uses
             * only the reusable scratch above, so it stays O(1) in stack memory.
             */
            for (int i = 0; i < drawList.size(); i++) {
                DrawList.DrawItem item = drawList.get(i);
                pushModelMatrix(cmd, geometryLayout, item.transform(), modelScratch);
                drawMesh(cmd, item.mesh(), vertexScratch, offsetScratch);
            }

            vkCmdEndRendering(cmd);
        }
    }

    // ===============================================================
    // Lighting Pass
    // ===============================================================

    /**
     * Transitions the G-buffer targets to shader-read, the HDR target to colour
     * attachment, and runs the fullscreen lighting shader into the HDR target.
     */
    private static void recordLighting(VkCommandBuffer cmd, GBuffer gBuffer,
                                       int width, int height, int frameIndex,
                                       DeferredPipelines pipelines,
                                       DeferredFrameResources resources) {
        transitionColorToShaderRead(cmd, gBuffer.albedo().image());
        transitionColorToShaderRead(cmd, gBuffer.normal().image());
        transitionColorToShaderRead(cmd, gBuffer.material().image());
        VulkanBarriers.transition(cmd, gBuffer.depth().image(), VK_IMAGE_ASPECT_DEPTH_BIT,
                VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT, VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
        transitionColorToAttachment(cmd, gBuffer.light().image());

        try (MemoryStack stack = stackPush()) {
            VkRenderingAttachmentInfo.Buffer colors = VkRenderingAttachmentInfo.calloc(1, stack);
            colorAttachment(colors.get(0), gBuffer.light().view(), stack, 0.0f, 0.0f, 0.0f, 1.0f);

            beginRendering(cmd, stack, width, height, colors, null);
            setViewportScissor(cmd, stack, width, height);

            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines.lightingPipeline());
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                    pipelines.lightingPipelineLayout(), 0,
                    stack.longs(resources.lightingSet(frameIndex)), null);
            vkCmdDraw(cmd, 3, 1, 0, 0);

            vkCmdEndRendering(cmd);
        }
    }

    // ===============================================================
    // Present Pass
    // ===============================================================

    /**
     * Transitions the HDR target to shader-read and the swapchain image to colour
     * attachment, tonemaps into the swapchain, then transitions it to present.
     */
    private static void recordPresent(VkCommandBuffer cmd, GBuffer gBuffer,
                                      VulkanSwapchain swapchain, int imageIndex,
                                      int width, int height,
                                      DeferredPipelines pipelines,
                                      DeferredFrameResources resources,
                                      SceneLighting lighting,
                                      UiPass uiPass,
                                      engine.helios.rendering.rendering.frame.UiDrawData uiData,
                                      int frameIndex,
                                      long bindlessSet) {
        transitionColorToShaderRead(cmd, gBuffer.light().image());

        long swapImage = swapchain.images()[imageIndex];
        VulkanBarriers.transition(cmd, swapImage, VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);

        try (MemoryStack stack = stackPush()) {
            VkRenderingAttachmentInfo.Buffer colors = VkRenderingAttachmentInfo.calloc(1, stack);
            colorAttachment(colors.get(0), swapchain.imageViews()[imageIndex], stack,
                    0.0f, 0.0f, 0.0f, 1.0f);

            beginRendering(cmd, stack, width, height, colors, null);
            setViewportScissor(cmd, stack, width, height);

            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines.presentPipeline());
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                    pipelines.presentPipelineLayout(), 0,
                    stack.longs(resources.presentSet()), null);

            ByteBuffer pushData = stack.malloc(4);
            pushData.putFloat(0, lighting.exposure());
            vkCmdPushConstants(cmd, pipelines.presentPipelineLayout(),
                    VK_SHADER_STAGE_FRAGMENT_BIT, 0, pushData);

            vkCmdDraw(cmd, 3, 1, 0, 0);

            // UI overlay: same swapchain attachment, alpha-blended on top.
            if (uiPass != null && uiData != null && !uiData.isEmpty()) {
                uiPass.record(cmd, frameIndex, uiData, pipelines, bindlessSet, width, height);
            }

            vkCmdEndRendering(cmd);
        }

        VulkanBarriers.transition(cmd, swapImage, VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0);
    }

    // ===============================================================
    // Uniform Writes
    // ===============================================================

    /**
     * Writes the camera view-projection (projection * view, Vulkan clip space)
     * into the mapped camera uniform buffer.
     */
    private static void writeCameraUniform(VulkanBuffer buffer, Camera camera) {
        Matrix4f viewProjection = new Matrix4f(camera.getProjectionMatrix()).mul(camera.getViewMatrix());
        ByteBuffer mapped = buffer.mapped();
        mapped.clear();
        FloatBuffer floats = mapped.asFloatBuffer();
        viewProjection.get(0, floats);
    }

    /**
     * Writes the lighting environment uniform: inverse view-projection (for
     * world-position reconstruction), camera position, and the sun and ambient
     * terms, matching the lighting.frag UBO layout.
     */
    private static void writeLightingUniform(VulkanBuffer buffer, Camera camera,
                                             SceneLighting lighting) {
        Matrix4f viewProjection = new Matrix4f(camera.getProjectionMatrix()).mul(camera.getViewMatrix());
        Matrix4f invViewProjection = new Matrix4f(viewProjection).invert();

        ByteBuffer mapped = buffer.mapped();
        mapped.clear();
        FloatBuffer floats = mapped.asFloatBuffer();

        invViewProjection.get(0, floats);
        int offset = 16;

        Vec3d camPos = camera.getPos();
        floats.put(offset, (float) camPos.getX()).put(offset + 1, (float) camPos.getY()).put(offset + 2, (float) camPos.getZ()).put(offset + 3, 1.0f);
        offset += 4;

        SceneLighting.DirectionalLight sun = lighting.sun();
        if (sun != null) {
            Vector3f d = sun.direction();
            floats.put(offset, d.x).put(offset + 1, d.y).put(offset + 2, d.z).put(offset + 3, sun.intensity());
            offset += 4;
            Vector3f c = sun.color();
            floats.put(offset, c.x).put(offset + 1, c.y).put(offset + 2, c.z).put(offset + 3, 1.0f);
            offset += 4;
        } else {
            for (int i = 0; i < 8; i++) {
                floats.put(offset + i, 0.0f);
            }
            offset += 8;
        }

        Vector3f ambient = lighting.ambientColor();
        floats.put(offset, ambient.x).put(offset + 1, ambient.y).put(offset + 2, ambient.z).put(offset + 3, 1.0f);
    }

    // ===============================================================
    // Draw Helpers
    // ===============================================================

    /**
     * Pushes the per-draw model matrix (64 bytes) into the vertex stage using a
     * caller-owned scratch buffer reused across the whole draw loop. Material data
     * is no longer pushed &mdash; it is indexed per vertex from the material
     * storage buffer &mdash; so the model matrix is the entire push range.
     *
     * @param scratch a 64-byte buffer reused every draw; overwritten in place.
     */
    private static void pushModelMatrix(VkCommandBuffer cmd, long layout,
                                        Matrix4f model, ByteBuffer scratch) {
        model.get(0, scratch);
        vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, scratch);
    }

    /**
     * Binds a mesh's vertex (and optional index) buffers and issues the draw,
     * using caller-owned single-element scratch buffers reused across the draw
     * loop so no per-draw allocation touches the frame stack.
     *
     * @param vertexScratch a one-long buffer for the vertex-buffer handle.
     * @param offsetScratch a one-long buffer holding a constant zero offset.
     */
    private static void drawMesh(VkCommandBuffer cmd, GpuMesh mesh,
                                 LongBuffer vertexScratch, LongBuffer offsetScratch) {
        VulkanMesh vkMesh = (VulkanMesh) mesh;
        vertexScratch.put(0, vkMesh.vertexBuffer());
        vkCmdBindVertexBuffers(cmd, 0, vertexScratch, offsetScratch);
        if (vkMesh.isIndexed()) {
            vkCmdBindIndexBuffer(cmd, vkMesh.indexBuffer(), 0, VK_INDEX_TYPE_UINT32);
            vkCmdDrawIndexed(cmd, vkMesh.indexCount(), 1, 0, 0, 0);
        } else {
            vkCmdDraw(cmd, vkMesh.vertexCount(), 1, 0, 0);
        }
    }

    // ===============================================================
    // Dynamic Rendering Helpers
    // ===============================================================

    private static void beginRendering(VkCommandBuffer cmd, MemoryStack stack,
                                       int width, int height,
                                       VkRenderingAttachmentInfo.Buffer colors,
                                       VkRenderingAttachmentInfo depthAttachment) {
        VkRenderingInfo info = VkRenderingInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_RENDERING_INFO)
                .layerCount(1)
                .pColorAttachments(colors);
        info.renderArea().offset().set(0, 0);
        info.renderArea().extent().set(width, height);
        if (depthAttachment != null) {
            info.pDepthAttachment(depthAttachment);
        }
        vkCmdBeginRendering(cmd, info);
    }

    private static void colorAttachment(VkRenderingAttachmentInfo attachment, long view,
                                        MemoryStack stack, float r, float g, float b, float a) {
        attachment
                .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                .imageView(view)
                .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                .loadOp(VK_ATTACHMENT_LOAD_OP_CLEAR)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
        attachment.clearValue().color().float32(0, r).float32(1, g).float32(2, b).float32(3, a);
    }

    private static void setViewportScissor(VkCommandBuffer cmd, MemoryStack stack,
                                           int width, int height) {
        VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
        viewport.get(0).x(0.0f).y(0.0f).width(width).height(height).minDepth(0.0f).maxDepth(1.0f);
        vkCmdSetViewport(cmd, 0, viewport);

        VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
        scissor.get(0).offset().set(0, 0);
        scissor.get(0).extent().set(width, height);
        vkCmdSetScissor(cmd, 0, scissor);
    }

    // ===============================================================
    // Barrier Shorthands
    // ===============================================================

    /**
     * Transitions a G-buffer colour target into the colour-attachment layout at
     * the start of the geometry pass.
     *
     * <p>The source scope waits on the previous frame's fragment-shader reads of
     * this image (the lighting pass sampling it), not merely top-of-pipe, so a
     * new frame cannot begin overwriting the shared G-buffer while the prior
     * frame is still sampling it. This is what makes a single shared G-buffer
     * safe across frames in flight without allocating a G-buffer per frame.
     */
    private static void transitionColorToAttachment(VkCommandBuffer cmd, long image) {
        VulkanBarriers.transition(cmd, image, VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
    }

    private static void transitionColorToShaderRead(VkCommandBuffer cmd, long image) {
        VulkanBarriers.transition(cmd, image, VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
    }
}
