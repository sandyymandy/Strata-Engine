package engine.helios.rendering.backend.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageMemoryBarrier;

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
}
