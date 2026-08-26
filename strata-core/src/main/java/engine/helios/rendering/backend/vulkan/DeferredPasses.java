package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.rendering.frame.DrawList;
import engine.helios.rendering.rendering.light.SceneLighting;
import engine.helios.rendering.rendering.mesh.ArenaMesh;
import engine.helios.rendering.rendering.mesh.GpuMesh;
import engine.strata.client.render.Camera;
import engine.strata.common.util.Vec3d;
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
import static org.lwjgl.vulkan.VK12.vkCmdDrawIndexedIndirectCount;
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
     * @param paletteSet     this frame's bone palette descriptor set.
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
                       long paletteSet,
                       OcclusionContext occlusion,
                       LodContext lod,
                       boolean wireframe,
                       UiPass uiPass,
                       engine.helios.rendering.rendering.frame.UiDrawData uiData) {
        int width = gBuffer.width();
        int height = gBuffer.height();

        writeCameraUniform(resources.cameraBuffer(frameIndex), camera);
        writeLightingUniform(resources.lightingBuffer(frameIndex), camera, lighting);

        recordGeometry(cmd, gBuffer, width, height, frameIndex, pipelines, resources,
                drawList, arenaVertexBuffer, arenaIndexBuffer, bindlessSet, materialSet,
                paletteSet, camera, occlusion, lod, wireframe);
        recordLighting(cmd, gBuffer, width, height, frameIndex, pipelines, resources);
        recordOverlay(cmd, gBuffer, width, height, frameIndex, pipelines, resources, drawList);
        recordPresent(cmd, gBuffer, swapchain, imageIndex, width, height, pipelines, resources,
                lighting, uiPass, uiData, frameIndex, bindlessSet);
    }

    // ===============================================================
    // Geometry Pass
    // ===============================================================

    /**
     * Records the geometry pass into the G-buffer, choosing between the two-phase
     * GPU occlusion path and the direct single-draw path.
     *
     * <p>When occlusion is active and there is chunk geometry to draw, hidden
     * chunks are culled on the GPU against a Hi-Z pyramid before they reach the
     * indirect draw (see {@link #recordGeometryOccluded}). Otherwise the whole
     * candidate set is drawn with one CPU-built indirect call
     * (see {@link #recordGeometryDirect}). Both paths write the identical G-buffer,
     * so nothing downstream of the geometry pass is aware of the difference.
     */
    private static void recordGeometry(VkCommandBuffer cmd, GBuffer gBuffer,
                                       int width, int height, int frameIndex,
                                       DeferredPipelines pipelines,
                                       DeferredFrameResources resources,
                                       DrawList drawList,
                                       long arenaVertexBuffer,
                                       long arenaIndexBuffer,
                                       long bindlessSet,
                                       long materialSet,
                                       long paletteSet,
                                       Camera camera,
                                       OcclusionContext occlusion,
                                       LodContext lod,
                                       boolean wireframe) {
        boolean hasArena = arenaVertexBuffer != VK_NULL_HANDLE && arenaIndexBuffer != VK_NULL_HANDLE;
        if (lod != null && lod.isActive() && hasArena) {
            recordGeometryLod(cmd, gBuffer, width, height, frameIndex, pipelines, resources,
                    drawList, arenaVertexBuffer, arenaIndexBuffer, bindlessSet, materialSet, paletteSet,
                    camera, lod);
        } else if (occlusion != null && occlusion.isActive() && hasArena && drawList.batchedSize() > 0) {
            recordGeometryOccluded(cmd, gBuffer, width, height, frameIndex, pipelines, resources,
                    drawList, arenaVertexBuffer, arenaIndexBuffer, bindlessSet, materialSet, paletteSet,
                    camera, occlusion, wireframe);
        } else {
            recordGeometryDirect(cmd, gBuffer, width, height, frameIndex, pipelines, resources,
                    drawList, arenaVertexBuffer, arenaIndexBuffer, bindlessSet, materialSet, paletteSet, wireframe);
        }
    }

    /**
     * The LOD path: runs the GPU octree traversal (which writes indirect draw
     * commands for the visible LOD-selected leaves), then draws the whole render
     * list with one {@code vkCmdDrawIndexedIndirectCount} against the shared arena.
     *
     * <p>The CPU has already synced the node buffer and draw-params table and staged
     * the top-node frontier for this frame; here the traversal runs, its render
     * commands are drawn into a freshly-cleared G-buffer, and any direct debug meshes
     * are appended. The Hi-Z test in the walk is disabled for now (frustum + the CPU
     * tree's leaf structure select detail); occlusion is a later enhancement.
     */
    private static void recordGeometryLod(VkCommandBuffer cmd, GBuffer gBuffer,
                                          int width, int height, int frameIndex,
                                          DeferredPipelines pipelines,
                                          DeferredFrameResources resources,
                                          DrawList drawList,
                                          long arenaVertexBuffer,
                                          long arenaIndexBuffer,
                                          long bindlessSet,
                                          long materialSet,
                                          long paletteSet,
                                          Camera camera,
                                          LodContext lod) {
        NodeTraversalResources res = lod.resources();
        int maxMip = lod.hiZ() != null ? lod.hiZ().mipCount() - 1 : 0;
        Matrix4f viewProjection = new Matrix4f(camera.getProjectionMatrix())
                .mul(camera.getViewMatrix());

        // Walk the tree: seed -> dispatch frontiers -> render commands + readback.
        NodeTraversalPass.record(cmd, frameIndex, lod.pipelines(), res,
                viewProjection, width, height, maxMip, false);

        transitionGeometryTargets(cmd, gBuffer);
        try (MemoryStack stack = stackPush()) {
            ByteBuffer modelScratch = stack.malloc(64);
            LongBuffer vertexScratch = stack.mallocLong(1);
            LongBuffer offsetScratch = stack.mallocLong(1).put(0, 0L);

            beginGeometryRendering(cmd, stack, gBuffer, width, height, true);
            setViewportScissor(cmd, stack, width, height);
            bindGeometryState(cmd, stack, pipelines, resources, frameIndex, bindlessSet, materialSet);
            bindArena(cmd, pipelines.geometryPipelineLayout(), arenaVertexBuffer, arenaIndexBuffer,
                    modelScratch, vertexScratch, offsetScratch);
            vkCmdDrawIndexedIndirectCount(cmd, res.renderBuffer(frameIndex), 0L,
                    res.countBuffer(frameIndex), NodeTraversalResources.renderCountOffset(),
                    NodeTraversalResources.MAX_RENDER, NodeTraversalResources.DRAW_CMD_STRIDE);

            drawDirectMeshes(cmd, stack, drawList, pipelines, resources, frameIndex,
                    bindlessSet, materialSet, paletteSet,
                    modelScratch, vertexScratch, offsetScratch);
            vkCmdEndRendering(cmd);
        }
    }

    /**
     * The direct path: transitions the G-buffer, then draws the whole visible
     * chunk set with one CPU-built {@code vkCmdDrawIndexedIndirect} plus any direct
     * debug meshes. Used when GPU occlusion is disabled or there is no arena
     * geometry this frame.
     */
    private static void recordGeometryDirect(VkCommandBuffer cmd, GBuffer gBuffer,
                                             int width, int height, int frameIndex,
                                             DeferredPipelines pipelines,
                                             DeferredFrameResources resources,
                                             DrawList drawList,
                                             long arenaVertexBuffer,
                                             long arenaIndexBuffer,
                                             long bindlessSet,
                                             long materialSet,
                                             long paletteSet,
                                             boolean wireframe) {
        transitionGeometryTargets(cmd, gBuffer);

        try (MemoryStack stack = stackPush()) {
            ByteBuffer modelScratch = stack.malloc(64);
            LongBuffer vertexScratch = stack.mallocLong(1);
            LongBuffer offsetScratch = stack.mallocLong(1).put(0, 0L);

            beginGeometryRendering(cmd, stack, gBuffer, width, height, true);
            setViewportScissor(cmd, stack, width, height);
            bindGeometryState(cmd, stack, pipelines, resources, frameIndex, bindlessSet, materialSet);

            long geometryLayout = pipelines.geometryPipelineLayout();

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
                bindArena(cmd, geometryLayout, arenaVertexBuffer, arenaIndexBuffer,
                        modelScratch, vertexScratch, offsetScratch);
                vkCmdDrawIndexedIndirect(cmd, resources.indirectBuffer(frameIndex).handle(),
                        0L, draws, DeferredFrameResources.INDIRECT_CMD_SIZE);

                if (wireframe) {
                    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines.wireframePipeline());
                    vkCmdDrawIndexedIndirect(cmd, resources.indirectBuffer(frameIndex).handle(),
                            0L, draws, DeferredFrameResources.INDIRECT_CMD_SIZE);
                    bindGeometryState(cmd, stack, pipelines, resources, frameIndex, bindlessSet, materialSet);
                }
            }

            drawDirectMeshes(cmd, stack, drawList, pipelines, resources, frameIndex,
                        bindlessSet, materialSet, paletteSet,
                        modelScratch, vertexScratch, offsetScratch);
            vkCmdEndRendering(cmd);
        }
    }

    /**
     * The two-phase GPU occlusion path. Draws the chunks that were visible last
     * frame, builds a Hi-Z pyramid from that depth, then tests every candidate
     * against the pyramid and draws the ones now visible that were not already
     * drawn. Because the phase-1 depth holds only a subset of the true occluders,
     * the Hi-Z is more permissive than reality, so the test can only over-draw,
     * never drop a visible chunk.
     */
    private static void recordGeometryOccluded(VkCommandBuffer cmd, GBuffer gBuffer,
                                               int width, int height, int frameIndex,
                                               DeferredPipelines pipelines,
                                               DeferredFrameResources resources,
                                               DrawList drawList,
                                               long arenaVertexBuffer,
                                               long arenaIndexBuffer,
                                               long bindlessSet,
                                               long materialSet,
                                               long paletteSet,
                                               Camera camera,
                                               OcclusionContext occlusion,
                                               boolean wireframe) {
        OcclusionResources occ = occlusion.resources();
        OcclusionPipelines op = occlusion.pipelines();
        HiZPyramid hiz = occlusion.hiZ();

        boolean frozen = camera.isCullFrozen();
        int draws = Math.min(drawList.batchedSize(), OcclusionResources.MAX_DRAWS);
        for (int i = 0; i < draws; i++) {
            occ.writeCandidate(frameIndex, i, drawList.batched(i));
        }

        Matrix4f viewProjection = new Matrix4f(camera.getProjectionMatrix())
                .mul(camera.getViewMatrix());
        int maxMip = hiz.mipCount() - 1;
        long geometryLayout = pipelines.geometryPipelineLayout();
        long cullLayout = op.cullPipelineLayout();

        try (MemoryStack stack = stackPush()) {
            ByteBuffer modelScratch = stack.malloc(64);
            LongBuffer vertexScratch = stack.mallocLong(1);
            LongBuffer offsetScratch = stack.mallocLong(1).put(0, 0L);
            ByteBuffer cullPush = stack.malloc(OcclusionPipelines.CULL_PUSH_SIZE);

            // ── Phase 1 cull: reset counts, emit the visible-last-frame set ──────
            vkCmdFillBuffer(cmd, occ.countBuffer(frameIndex), 0,
                    OcclusionResources.COUNT_BYTES, 0);
            VulkanBarriers.memoryBarrier(cmd,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
            /*
             * The persistent visibility buffer is shared across frames in flight:
             * a previous frame's phase-2 wrote it and this phase-1 reads it. Make
             * those cross-frame writes visible to this read explicitly, so phase 1
             * never sees a stale "all visible" state that would defeat culling.
             */
            VulkanBarriers.memoryBarrier(cmd,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);

            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, op.cullPipeline());
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, cullLayout, 0,
                    stack.longs(occ.cullSet(frameIndex)), null);
            writeCullPush(cmd, cullLayout, cullPush, viewProjection, width, height,
                    1, draws, maxMip, OcclusionResources.MAX_DRAWS);
            vkCmdDispatch(cmd, groups(draws, 64), 1, 1);

            VulkanBarriers.memoryBarrier(cmd,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                    VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT, VK_ACCESS_INDIRECT_COMMAND_READ_BIT);

            // ── Phase 1 draw: clear the G-buffer and lay down last-frame occluders ─
            transitionGeometryTargets(cmd, gBuffer);
            beginGeometryRendering(cmd, stack, gBuffer, width, height, true);
            setViewportScissor(cmd, stack, width, height);
            bindGeometryState(cmd, stack, pipelines, resources, frameIndex, bindlessSet, materialSet);
            bindArena(cmd, geometryLayout, arenaVertexBuffer, arenaIndexBuffer,
                    modelScratch, vertexScratch, offsetScratch);
            vkCmdDrawIndexedIndirectCount(cmd, occ.indirectA(frameIndex), 0L,
                    occ.countBuffer(frameIndex), 0L, draws, OcclusionResources.INDIRECT_STRIDE);

            if (frozen) {
                /*
                 * Debug cull freeze: phase 1 already drew the set that was visible
                 * at freeze time (visibility is not updated while frozen). Draw the
                 * debug overlays into the same pass and stop here, skipping the Hi-Z
                 * rebuild and phase 2 so the frozen visible set holds while the live
                 * camera moves around it.
                 */
                if (wireframe) {
                    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines.wireframePipeline());
                    vkCmdDrawIndexedIndirectCount(cmd, occ.indirectA(frameIndex), 0L,
                            occ.countBuffer(frameIndex), 0L, draws, OcclusionResources.INDIRECT_STRIDE);
                    bindGeometryState(cmd, stack, pipelines, resources, frameIndex, bindlessSet, materialSet);
                }
                drawDirectMeshes(cmd, stack, drawList, pipelines, resources, frameIndex,
                        bindlessSet, materialSet, paletteSet,
                        modelScratch, vertexScratch, offsetScratch);
                vkCmdEndRendering(cmd);
                return;
            }
            vkCmdEndRendering(cmd);

            // ── Build the Hi-Z pyramid from the phase-1 depth ────────────────────
            VulkanBarriers.transition(cmd, gBuffer.depth().image(), VK_IMAGE_ASPECT_DEPTH_BIT,
                    VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT, VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
            VulkanBarriers.transitionMips(cmd, hiz.image(), VK_IMAGE_ASPECT_COLOR_BIT,
                    0, hiz.mipCount(), VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL,
                    VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);

            recordHiZBuild(cmd, stack, op, occ, hiz);

            VulkanBarriers.transitionMips(cmd, hiz.image(), VK_IMAGE_ASPECT_COLOR_BIT,
                    0, hiz.mipCount(), VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
            VulkanBarriers.transition(cmd, gBuffer.depth().image(), VK_IMAGE_ASPECT_DEPTH_BIT,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                    VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT,
                    VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                            | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT);

            // Order phase-1's indirect count read before phase-2's count write.
            VulkanBarriers.memoryBarrier(cmd,
                    VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT, VK_ACCESS_INDIRECT_COMMAND_READ_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT);

            // ── Phase 2 cull: test candidates against Hi-Z, emit newly-visible ───
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, op.cullPipeline());
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, cullLayout, 0,
                    stack.longs(occ.cullSet(frameIndex)), null);
            writeCullPush(cmd, cullLayout, cullPush, viewProjection, width, height,
                    2, draws, maxMip, OcclusionResources.MAX_DRAWS);
            vkCmdDispatch(cmd, groups(draws, 64), 1, 1);

            // Phase-2 writes feed the phase-2 draw (indirect + count), next frame's
            // phase-1 read of the persistent visibility buffer, and the diagnostic
            // count readback copy (transfer).
            VulkanBarriers.memoryBarrier(cmd,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                    VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
                            | VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_ACCESS_INDIRECT_COMMAND_READ_BIT | VK_ACCESS_SHADER_READ_BIT
                            | VK_ACCESS_TRANSFER_READ_BIT);
            occ.recordCountReadback(cmd, frameIndex);
            occ.recordVisibilityReadback(cmd, frameIndex);
            // Order phase-1 colour writes before phase-2 colour writes (same targets).
            VulkanBarriers.memoryBarrier(cmd,
                    VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                    VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);

            // ── Phase 2 draw: load phase-1 G-buffer, add the newly-visible set ───
            beginGeometryRendering(cmd, stack, gBuffer, width, height, false);
            setViewportScissor(cmd, stack, width, height);
            bindGeometryState(cmd, stack, pipelines, resources, frameIndex, bindlessSet, materialSet);
            bindArena(cmd, geometryLayout, arenaVertexBuffer, arenaIndexBuffer,
                    modelScratch, vertexScratch, offsetScratch);
            vkCmdDrawIndexedIndirectCount(cmd, occ.indirectB(frameIndex), 0L,
                    occ.countBuffer(frameIndex), (long) Integer.BYTES, draws,
                    OcclusionResources.INDIRECT_STRIDE);

            if (wireframe) {
                // Overlay both drawn sets (phase 1 in A, phase 2 in B) as wireframe.
                vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines.wireframePipeline());
                vkCmdDrawIndexedIndirectCount(cmd, occ.indirectA(frameIndex), 0L,
                        occ.countBuffer(frameIndex), 0L, draws, OcclusionResources.INDIRECT_STRIDE);
                vkCmdDrawIndexedIndirectCount(cmd, occ.indirectB(frameIndex), 0L,
                        occ.countBuffer(frameIndex), (long) Integer.BYTES, draws,
                        OcclusionResources.INDIRECT_STRIDE);
                bindGeometryState(cmd, stack, pipelines, resources, frameIndex, bindlessSet, materialSet);
            }

            drawDirectMeshes(cmd, stack, drawList, pipelines, resources, frameIndex,
                        bindlessSet, materialSet, paletteSet,
                        modelScratch, vertexScratch, offsetScratch);
            vkCmdEndRendering(cmd);
        }
    }

    // ===============================================================
    // Geometry Recording Helpers
    // ===============================================================

    /**
     * Transitions the three G-buffer colour targets and the depth target into
     * their attachment layouts at the start of the geometry pass.
     */
    private static void transitionGeometryTargets(VkCommandBuffer cmd, GBuffer gBuffer) {
        transitionColorToAttachment(cmd, gBuffer.albedo().image());
        transitionColorToAttachment(cmd, gBuffer.normal().image());
        transitionColorToAttachment(cmd, gBuffer.material().image());
        VulkanBarriers.transition(cmd, gBuffer.depth().image(), VK_IMAGE_ASPECT_DEPTH_BIT,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL,
                VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
                VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT,
                VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
    }

    /**
     * Begins dynamic rendering into the G-buffer colour targets and depth. When
     * {@code clear} is true both are cleared (depth to the reverse-Z far value of
     * 0); otherwise both are loaded, preserving a previous phase's contents.
     */
    private static void beginGeometryRendering(VkCommandBuffer cmd, MemoryStack stack,
                                               GBuffer gBuffer, int width, int height,
                                               boolean clear) {
        int loadOp = clear ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD;
        long[] views = {gBuffer.albedo().view(), gBuffer.normal().view(), gBuffer.material().view()};

        VkRenderingAttachmentInfo.Buffer colors = VkRenderingAttachmentInfo.calloc(3, stack);
        for (int i = 0; i < 3; i++) {
            VkRenderingAttachmentInfo a = colors.get(i)
                    .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                    .imageView(views[i])
                    .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .loadOp(loadOp)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            a.clearValue().color().float32(0, 0.0f).float32(1, 0.0f).float32(2, 0.0f).float32(3, 0.0f);
        }

        VkRenderingAttachmentInfo depthAttachment = VkRenderingAttachmentInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                .imageView(gBuffer.depth().view())
                .imageLayout(VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL)
                .loadOp(loadOp)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
        depthAttachment.clearValue().depthStencil().set(0.0f, 0);

        beginRendering(cmd, stack, width, height, colors, depthAttachment);
    }

    /**
     * Binds the geometry pipeline and its three descriptor sets (camera UBO,
     * bindless texture array, material storage buffer). The latter two are global
     * and identical every draw, so binding here keeps each draw to a push + draw.
     */
    private static void bindGeometryState(VkCommandBuffer cmd, MemoryStack stack,
                                          DeferredPipelines pipelines,
                                          DeferredFrameResources resources, int frameIndex,
                                          long bindlessSet, long materialSet) {
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines.geometryPipeline());
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                pipelines.geometryPipelineLayout(), 0,
                stack.longs(resources.geometrySet(frameIndex), bindlessSet, materialSet), null);
    }

    /**
     * Pushes the identity model matrix (arena vertices are already world-space)
     * and binds the shared arena vertex and index buffers, readying the arena for
     * an indexed indirect draw.
     */
    private static void bindArena(VkCommandBuffer cmd, long geometryLayout,
                                  long arenaVertexBuffer, long arenaIndexBuffer,
                                  ByteBuffer modelScratch, LongBuffer vertexScratch,
                                  LongBuffer offsetScratch) {
        pushModelMatrix(cmd, geometryLayout, IDENTITY, modelScratch);
        vertexScratch.put(0, arenaVertexBuffer);
        vkCmdBindVertexBuffers(cmd, 0, vertexScratch, offsetScratch);
        vkCmdBindIndexBuffer(cmd, arenaIndexBuffer, 0, VK_INDEX_TYPE_UINT32);
    }

    /**
     * Draws the geometry that owns standalone buffers and carries its own model
     * transform &mdash; entity parts and debug meshes &mdash; then the skinned
     * lane. Small and O(1) in stack memory thanks to the reused scratch buffers.
     *
     * <p>Both lanes are recorded here, at the end of whichever geometry path ran,
     * so an entity's rigid and weighted parts always land in the same G-buffer
     * under the same depth state.
     */
    private static void drawDirectMeshes(VkCommandBuffer cmd, MemoryStack stack, DrawList drawList,
                                         DeferredPipelines pipelines,
                                         DeferredFrameResources resources, int frameIndex,
                                         long bindlessSet, long materialSet, long paletteSet,
                                         ByteBuffer modelScratch, LongBuffer vertexScratch,
                                         LongBuffer offsetScratch) {
        long geometryLayout = pipelines.geometryPipelineLayout();
        for (int i = 0; i < drawList.size(); i++) {
            DrawList.DrawItem item = drawList.get(i);
            pushModelMatrix(cmd, geometryLayout, item.transform(), modelScratch);
            drawMesh(cmd, item.mesh(), vertexScratch, offsetScratch);
        }
        recordSkinned(cmd, stack, drawList, pipelines, resources, frameIndex,
                bindlessSet, materialSet, paletteSet, vertexScratch, offsetScratch);
    }

    /**
     * Draws the skinned lane: the skinned pipeline bound once, then a push and a
     * draw per part, each naming the run of palette slots its entity's bones
     * occupy.
     *
     * <p>Leaves the geometry pipeline rebound, so that a draw added after this one
     * is not silently recorded against the skinned vertex layout.
     */
    private static void recordSkinned(VkCommandBuffer cmd, MemoryStack stack, DrawList drawList,
                                      DeferredPipelines pipelines, DeferredFrameResources resources,
                                      int frameIndex, long bindlessSet, long materialSet,
                                      long paletteSet, LongBuffer vertexScratch,
                                      LongBuffer offsetScratch) {
        if (drawList.skinnedSize() == 0) {
            return;
        }
        long layout = pipelines.skinnedPipelineLayout();
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines.skinnedPipeline());
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0,
                stack.longs(resources.geometrySet(frameIndex), bindlessSet, materialSet,
                        paletteSet), null);

        ByteBuffer push = stack.malloc(DeferredPipelines.SKINNED_PUSH_SIZE);
        for (int i = 0; i < drawList.skinnedSize(); i++) {
            DrawList.SkinnedItem item = drawList.skinned(i);
            item.transform().get(0, push);
            push.putInt(64, item.boneBase());
            push.putInt(68, item.boneCount());
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, push);
            drawMesh(cmd, item.mesh(), vertexScratch, offsetScratch);
        }

        bindGeometryState(cmd, stack, pipelines, resources, frameIndex, bindlessSet, materialSet);
    }

    /**
     * Records the Hi-Z build: seed mip 0 from the scene depth, then reduce each
     * successive level with a compute→compute barrier between dispatches so every
     * level's writes are visible before the next level reads them.
     */
    private static void recordHiZBuild(VkCommandBuffer cmd, MemoryStack stack,
                                       OcclusionPipelines op, OcclusionResources occ,
                                       HiZPyramid hiz) {
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, op.seedPipeline());
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, op.seedPipelineLayout(), 0,
                stack.longs(occ.seedSet()), null);
        ByteBuffer seedPush = stack.malloc(OcclusionPipelines.SEED_PUSH_SIZE);
        seedPush.putInt(0, hiz.mipWidth(0)).putInt(4, hiz.mipHeight(0));
        vkCmdPushConstants(cmd, op.seedPipelineLayout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, seedPush);
        vkCmdDispatch(cmd, groups(hiz.mipWidth(0), 8), groups(hiz.mipHeight(0), 8), 1);

        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, op.reducePipeline());
        ByteBuffer reducePush = stack.malloc(OcclusionPipelines.REDUCE_PUSH_SIZE);
        for (int i = 0; i < hiz.mipCount() - 1; i++) {
            VulkanBarriers.memoryBarrier(cmd,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, op.reducePipelineLayout(), 0,
                    stack.longs(occ.reduceSet(i)), null);
            reducePush.putInt(0, hiz.mipWidth(i)).putInt(4, hiz.mipHeight(i))
                    .putInt(8, hiz.mipWidth(i + 1)).putInt(12, hiz.mipHeight(i + 1));
            vkCmdPushConstants(cmd, op.reducePipelineLayout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, reducePush);
            vkCmdDispatch(cmd, groups(hiz.mipWidth(i + 1), 8), groups(hiz.mipHeight(i + 1), 8), 1);
        }
    }

    /**
     * Writes the chunk-cull push constants (view-projection, screen size, phase,
     * candidate count, and the Hi-Z mip ceiling) and pushes them to the compute
     * stage.
     */
    private static void writeCullPush(VkCommandBuffer cmd, long layout, ByteBuffer push,
                                      Matrix4f viewProjection, int width, int height,
                                      int phase, int candidateCount, int maxMip, int maxDraws) {
        viewProjection.get(0, push);
        push.putFloat(64, (float) width);
        push.putFloat(68, (float) height);
        push.putInt(72, phase);
        push.putInt(76, candidateCount);
        push.putInt(80, maxMip);
        push.putInt(84, maxDraws);
        vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
    }

    /** @return the number of workgroups covering {@code count} items at {@code localSize} per group. */
    private static int groups(int count, int localSize) {
        return Math.max(1, (count + localSize - 1) / localSize);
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
    // Transparent Overlay Pass
    // ===============================================================

    /**
     * Draws translucent debug geometry (e.g. the frozen-frustum faces) into the
     * HDR light target after lighting, alpha-blended and depth-tested (reverse-Z,
     * no write) against the scene depth, so overlay surfaces are hidden where solid
     * geometry is in front and show through where they are not. A no-op when there
     * is no transparent geometry this frame, which leaves the light and depth
     * layouts exactly as the lighting pass produced them for the present pass.
     */
    private static void recordOverlay(VkCommandBuffer cmd, GBuffer gBuffer,
                                      int width, int height, int frameIndex,
                                      DeferredPipelines pipelines,
                                      DeferredFrameResources resources,
                                      DrawList drawList) {
        int count = drawList.transparentSize();
        if (count == 0) {
            return;
        }

        // Order the lighting pass's colour writes before the overlay's blend, and
        // move depth from the lighting pass's shader-read back to a (read-only)
        // depth attachment so the overlay can test against it.
        VulkanBarriers.transition(cmd, gBuffer.light().image(), VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT);
        VulkanBarriers.transition(cmd, gBuffer.depth().image(), VK_IMAGE_ASPECT_DEPTH_BIT,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL,
                VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT,
                VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT, VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT);

        try (MemoryStack stack = stackPush()) {
            VkRenderingAttachmentInfo.Buffer colors = VkRenderingAttachmentInfo.calloc(1, stack);
            colors.get(0)
                    .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                    .imageView(gBuffer.light().view())
                    .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);

            VkRenderingAttachmentInfo depthAttachment = VkRenderingAttachmentInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO)
                    .imageView(gBuffer.depth().view())
                    .imageLayout(VK_IMAGE_LAYOUT_DEPTH_ATTACHMENT_OPTIMAL)
                    .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);

            beginRendering(cmd, stack, width, height, colors, depthAttachment);
            setViewportScissor(cmd, stack, width, height);

            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipelines.overlayPipeline());
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS,
                    pipelines.overlayPipelineLayout(), 0,
                    stack.longs(resources.geometrySet(frameIndex)), null);

            ByteBuffer colorPush = stack.malloc(16);
            LongBuffer vertexScratch = stack.mallocLong(1);
            LongBuffer offsetScratch = stack.mallocLong(1).put(0, 0L);

            for (int i = 0; i < count; i++) {
                DrawList.TransparentItem item = drawList.transparent(i);
                colorPush.putFloat(0, item.r()).putFloat(4, item.g())
                        .putFloat(8, item.b()).putFloat(12, item.a());
                vkCmdPushConstants(cmd, pipelines.overlayPipelineLayout(),
                        VK_SHADER_STAGE_FRAGMENT_BIT, 0, colorPush);
                drawMesh(cmd, item.mesh(), vertexScratch, offsetScratch);
            }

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
        /*
         * The source stage is the one the acquire semaphore is waited at, not
         * TOP_OF_PIPE. The submit waits for image acquisition at
         * COLOR_ATTACHMENT_OUTPUT, and a transition that begins at the top of the pipe
         * has no execution dependency with that wait — so the layout change may run
         * while the presentation engine is still reading the image it just handed over.
         * Synchronisation validation names this exactly: a write-after-read hazard
         * against vkAcquireNextImageKHR.
         */
        VulkanBarriers.transition(cmd, swapImage, VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, 0,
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
