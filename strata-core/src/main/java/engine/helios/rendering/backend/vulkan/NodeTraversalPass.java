package engine.helios.rendering.backend.vulkan;

import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// NodeTraversalPass
// ===============================================================

/**
 * Records the multi-dispatch compute pass that walks the LOD octree, producing the
 * render list and the build-request list for one frame. The CPU driver seeds the
 * first frontier and reads the request list back afterwards; everything between is
 * on the GPU.
 *
 * <p>The traversal is breadth-first, one frontier per dispatch. Each dispatch reads
 * the current frontier from one work queue and appends the next frontier to the
 * other; the two {@link NodeTraversalResources} descriptor sets swap those roles by
 * parity, so odd and even iterations alternate sets. Between iterations the shared
 * counts block is shuffled &mdash; the frontier just produced becomes the next
 * frontier to consume ({@code queueInCount <- queueOutCount}, then
 * {@code queueOutCount <- 0}) &mdash; while the render and request counts keep
 * accumulating across all iterations.
 *
 * <p><b>Dispatch sizing (de-risked):</b> rather than GPU-driven indirect dispatch
 * whose args the shader feeds itself &mdash; the intricate, device-only-verifiable
 * path &mdash; each iteration dispatches enough workgroups to cover the entire
 * queue capacity and the shader's {@code i >= queueInCount} guard early-outs the
 * surplus. This never drops a node and removes the self-feeding indirect-args
 * hazard entirely; moving to {@code vkCmdDispatchIndirect} against the counts the
 * shader already maintains is a later optimisation once the walk is validated
 * on-device.
 *
 * <p>Not yet invoked by the frame; the {@link VulkanBackend} wiring and the
 * strata-core driver that owns the node tree are the next increment. Package-scoped
 * to the Vulkan backend.
 */
final class NodeTraversalPass {

    /**
     * Dispatches to drive: LOD levels (0..{@code MAX_LEVEL}) plus one, so the
     * frontier can descend from the coarsest level to level 0 and still process the
     * final leaves. Matches {@code SectionPos.MAX_LEVEL + 1}.
     */
    private static final int MAX_ITERATIONS = 6;

    /** Workgroups per iteration: covers the whole queue capacity (see class note on sizing). */
    private static final int TRAVERSAL_GROUPS =
            (NodeTraversalResources.MAX_QUEUE + 63) / 64;

    // Byte offsets within the counts block that the per-iteration shuffle touches.
    private static final int QUEUE_IN_OFFSET = 0;
    private static final int QUEUE_OUT_OFFSET = Integer.BYTES;

    private NodeTraversalPass() {
    }

    // ===============================================================
    // Recording
    // ===============================================================

    /**
     * Records the seed, the traversal dispatch loop, and the request/count readback
     * into an open command buffer. The caller must have already staged the frontier
     * with {@link NodeTraversalResources#writeSeed} and synced the node buffer with
     * {@link NodeTraversalResources#syncNodes} for this frame.
     *
     * @param cmd             the open command buffer.
     * @param frame           the frame-in-flight index.
     * @param pipelines       the traversal pipeline.
     * @param res             the traversal resources.
     * @param viewProjection  the camera view-projection for this frame.
     * @param width           the render target width in pixels.
     * @param height          the render target height in pixels.
     * @param maxMip          the Hi-Z pyramid's top mip index.
     * @param useHiZ          whether to apply the Hi-Z occlusion test in the walk.
     */
    static void record(VkCommandBuffer cmd, int frame,
                       NodeTraversalPipelines pipelines, NodeTraversalResources res,
                       Matrix4f viewProjection, int width, int height, int maxMip,
                       boolean useHiZ) {
        long layout = pipelines.pipelineLayout();
        try (MemoryStack stack = stackPush()) {
            ByteBuffer push = stack.malloc(NodeTraversalPipelines.TRAVERSE_PUSH_SIZE);
            writePush(push, viewProjection, width, height, maxMip, useHiZ);

            // ── Seed the first frontier: staged counts + top ids -> counts + queue A ──
            res.recordSeed(cmd, frame);
            VulkanBarriers.memoryBarrier(cmd,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);

            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipelines.pipeline());

            for (int iter = 0; iter < MAX_ITERATIONS; iter++) {
                long set = (iter & 1) == 0 ? res.evenSet(frame) : res.oddSet(frame);
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0,
                        stack.longs(set), null);
                vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
                vkCmdDispatch(cmd, TRAVERSAL_GROUPS, 1, 1);

                // Make this iteration's queue + counts writes visible to the next
                // iteration's read and to the shuffle transfer.
                VulkanBarriers.memoryBarrier(cmd,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT
                                | VK_ACCESS_TRANSFER_WRITE_BIT);

                if (iter < MAX_ITERATIONS - 1) {
                    recordCountShuffle(cmd, stack, res.countBuffer(frame));
                }
            }

            // Make the compute writes available to both the readback transfer and
            // the indirect draw that consumes the render-command + count buffers.
            VulkanBarriers.memoryBarrier(cmd,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT,
                    VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_INDIRECT_COMMAND_READ_BIT);
            // ── Read back the accumulated counts + request ids (the one GPU->CPU sync) ──
            res.recordReadback(cmd, frame);
        }
    }

    /**
     * Promotes the frontier just produced into the next frontier to consume:
     * {@code queueInCount <- queueOutCount}, then {@code queueOutCount <- 0}. The
     * copy reads {@code queueOutCount} and the fill rewrites it, so they are ordered
     * by a transfer-stage barrier; a final transfer-&gt;compute barrier makes the new
     * counts visible to the next dispatch. Render and request counts are untouched,
     * so they accumulate across iterations.
     */
    private static void recordCountShuffle(VkCommandBuffer cmd, MemoryStack stack, long counts) {
        VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack)
                .srcOffset(QUEUE_OUT_OFFSET).dstOffset(QUEUE_IN_OFFSET).size(Integer.BYTES);
        vkCmdCopyBuffer(cmd, counts, counts, region);

        // WAR on queueOutCount: the copy must read it before the fill zeroes it.
        VulkanBarriers.memoryBarrier(cmd,
                VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT,
                VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT);
        vkCmdFillBuffer(cmd, counts, QUEUE_OUT_OFFSET, Integer.BYTES, 0);

        VulkanBarriers.memoryBarrier(cmd,
                VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT);
    }

    /** Writes the 96-byte traversal push block; layout matches {@code node_traverse.comp}. */
    private static void writePush(ByteBuffer push, Matrix4f viewProjection,
                                  int width, int height, int maxMip, boolean useHiZ) {
        viewProjection.get(0, push);
        push.putFloat(64, (float) width);
        push.putFloat(68, (float) height);
        push.putInt(72, maxMip);
        push.putInt(76, NodeTraversalResources.MAX_RENDER);
        push.putInt(80, NodeTraversalResources.MAX_REQUESTS);
        push.putInt(84, NodeTraversalResources.MAX_QUEUE);
        push.putInt(88, useHiZ ? 1 : 0);
        push.putInt(92, 0);
    }
}
