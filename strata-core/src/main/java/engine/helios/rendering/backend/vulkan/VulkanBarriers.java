package engine.helios.rendering.backend.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// VulkanBarriers
// ===============================================================

/**
 * Records image-layout transition barriers for the deferred pipeline.
 *
 * <p>Deferred rendering with dynamic rendering has no render-pass object to move
 * attachments between layouts automatically, so every transition &mdash; writing
 * the G-buffer, sampling it in the lighting pass, sampling the HDR target in the
 * present pass, and readying the swapchain image for presentation &mdash; is an
 * explicit {@code vkCmdPipelineBarrier}. Centralizing them here keeps the
 * per-pass recorders readable and the source/destination stage and access masks
 * consistent. Package-scoped to the Vulkan backend.
 */
final class VulkanBarriers {

    private VulkanBarriers() {
    }

    /**
     * Records a single image-memory barrier transitioning one image subresource
     * from one layout to another with explicit stage and access scopes.
     *
     * @param cmd       the open command buffer.
     * @param image     the {@code VkImage} to transition.
     * @param aspect    the aspect mask (colour or depth).
     * @param oldLayout the current layout.
     * @param newLayout the target layout.
     * @param srcStage  the source pipeline stage mask.
     * @param srcAccess the source access mask.
     * @param dstStage  the destination pipeline stage mask.
     * @param dstAccess the destination access mask.
     */
    static void transition(VkCommandBuffer cmd,
                           long image,
                           int aspect,
                           int oldLayout,
                           int newLayout,
                           int srcStage,
                           int srcAccess,
                           int dstStage,
                           int dstAccess) {
        try (MemoryStack stack = stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .oldLayout(oldLayout)
                    .newLayout(newLayout)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .srcAccessMask(srcAccess)
                    .dstAccessMask(dstAccess);
            barrier.subresourceRange()
                    .aspectMask(aspect)
                    .baseMipLevel(0).levelCount(1)
                    .baseArrayLayer(0).layerCount(1);

            vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, null, null, barrier);
        }
    }

    /**
     * Records a mip-range image-layout transition. Behaves like
     * {@link #transition} but over a contiguous run of mip levels, for images
     * such as the Hi-Z pyramid whose whole chain moves between the storage layout
     * used to build it and the sampled layout used to read it.
     *
     * @param baseMip    the first mip level to transition.
     * @param levelCount the number of mip levels to transition.
     */
    static void transitionMips(VkCommandBuffer cmd,
                               long image,
                               int aspect,
                               int baseMip,
                               int levelCount,
                               int oldLayout,
                               int newLayout,
                               int srcStage,
                               int srcAccess,
                               int dstStage,
                               int dstAccess) {
        try (MemoryStack stack = stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                    .oldLayout(oldLayout)
                    .newLayout(newLayout)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .srcAccessMask(srcAccess)
                    .dstAccessMask(dstAccess);
            barrier.subresourceRange()
                    .aspectMask(aspect)
                    .baseMipLevel(baseMip).levelCount(levelCount)
                    .baseArrayLayer(0).layerCount(1);

            vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, null, null, barrier);
        }
    }

    /**
     * Records a global memory barrier ordering and making visible one class of
     * memory access before another, with no specific resource. Used to chain the
     * occlusion compute dispatches to each other and to the indirect draws that
     * consume their output, where the dependency is on buffer contents rather than
     * an image layout.
     *
     * @param srcStage  the source pipeline stage mask.
     * @param srcAccess the source access mask.
     * @param dstStage  the destination pipeline stage mask.
     * @param dstAccess the destination access mask.
     */
    static void memoryBarrier(VkCommandBuffer cmd,
                              int srcStage,
                              int srcAccess,
                              int dstStage,
                              int dstAccess) {
        try (MemoryStack stack = stackPush()) {
            VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_BARRIER)
                    .srcAccessMask(srcAccess)
                    .dstAccessMask(dstAccess);
            vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, barrier, null, null);
        }
    }
}
