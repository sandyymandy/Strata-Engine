package engine.helios.rendering.backend.vulkan;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;
import java.util.function.Consumer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// VulkanTransientCommands
// ===============================================================

/**
 * Runs a short-lived, one-time-submit command buffer and waits for it to
 * complete on a dedicated fence.
 *
 * <p>Texture upload and mipmap generation each need to record a handful of
 * transfer commands, submit them once, and block until done. Centralizing that
 * here avoids open-coding the allocate/begin/end/submit/fence-wait/free dance in
 * every caller, and &mdash; critically &mdash; waits on a per-submission fence
 * rather than stalling the whole graphics queue, so these transfers never
 * corrupt an in-flight frame's timeline. Package-scoped to the Vulkan backend.
 */
final class VulkanTransientCommands {

    private VulkanTransientCommands() {
    }

    /**
     * Allocates a primary command buffer, records {@code recorder} into it, and
     * submits it with a fence that is waited on before returning.
     *
     * @param device   the owning device.
     * @param recorder records the transient commands into the open buffer.
     */
    static void run(VulkanDevice device, Consumer<VkCommandBuffer> recorder) {
        try (MemoryStack stack = stackPush()) {
            VkCommandBufferAllocateInfo allocInfo = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandPool(device.commandPool())
                    .commandBufferCount(1);
            PointerBuffer pCmd = stack.mallocPointer(1);
            check(vkAllocateCommandBuffers(device.logical(), allocInfo, pCmd),
                    "Allocating a transient command buffer");
            VkCommandBuffer cmd = new VkCommandBuffer(pCmd.get(0), device.logical());

            VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            vkBeginCommandBuffer(cmd, beginInfo);
            recorder.accept(cmd);
            vkEndCommandBuffer(cmd);

            VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
            LongBuffer pFence = stack.mallocLong(1);
            check(vkCreateFence(device.logical(), fenceInfo, null, pFence),
                    "Creating a transient command fence");
            long fence = pFence.get(0);

            VkSubmitInfo submit = VkSubmitInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .pCommandBuffers(stack.pointers(cmd));
            check(vkQueueSubmit(device.graphicsQueue(), submit, fence),
                    "Submitting a transient command buffer");
            vkWaitForFences(device.logical(), pFence, true, Long.MAX_VALUE);

            vkDestroyFence(device.logical(), fence, null);
            vkFreeCommandBuffers(device.logical(), device.commandPool(), cmd);
        }
    }
}
