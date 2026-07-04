package engine.helios.backend.vulkan;

import engine.helios.util.HeliosLog;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static engine.helios.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// FrameSync
// ===============================================================

/**
 * Per-frame-in-flight synchronization primitives and the primary command buffer.
 *
 * <p>Double- or triple-buffering the frame lets the CPU record frame N+1 while
 * the GPU still renders frame N. Each in-flight slot owns:
 *
 * <ul>
 *   <li>an <b>image-available</b> semaphore (acquire → geometry pass),</li>
 *   <li>a <b>render-finished</b> semaphore (final pass → present),</li>
 *   <li>an <b>in-flight fence</b> that the CPU waits on before reusing the slot,</li>
 *   <li>a reusable primary command buffer.</li>
 * </ul>
 *
 * <p>The fence is created pre-signaled so the very first frame does not deadlock
 * waiting on work that never ran. Package-scoped to the Vulkan backend.
 */
final class FrameSync {

    private static final HeliosLog LOG = HeliosLog.of("Frame");

    private final VulkanDevice device;

    private final long imageAvailable;
    private final long renderFinished;
    private final long inFlightFence;
    private final VkCommandBuffer commandBuffer;

    // ===============================================================
    // Construction
    // ===============================================================

    FrameSync(VulkanDevice device) {
        this.device = device;
        try (MemoryStack stack = stackPush()) {
            VkSemaphoreCreateInfo semInfo = VkSemaphoreCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);

            LongBuffer p = stack.mallocLong(1);
            check(vkCreateSemaphore(device.logical(), semInfo, null, p),
                    "Creating image-available semaphore");
            this.imageAvailable = p.get(0);
            check(vkCreateSemaphore(device.logical(), semInfo, null, p),
                    "Creating render-finished semaphore");
            this.renderFinished = p.get(0);

            VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO)
                    .flags(VK_FENCE_CREATE_SIGNALED_BIT);
            check(vkCreateFence(device.logical(), fenceInfo, null, p),
                    "Creating in-flight fence");
            this.inFlightFence = p.get(0);

            VkCommandBufferAllocateInfo cmdInfo = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .commandPool(device.commandPool())
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(1);
            PointerBuffer pCmd = stack.mallocPointer(1);
            check(vkAllocateCommandBuffers(device.logical(), cmdInfo, pCmd),
                    "Allocating a per-frame command buffer");
            this.commandBuffer = new VkCommandBuffer(pCmd.get(0), device.logical());
        }
    }

    // ===============================================================
    // Access
    // ===============================================================

    long imageAvailable() {
        return imageAvailable;
    }

    long renderFinished() {
        return renderFinished;
    }

    long inFlightFence() {
        return inFlightFence;
    }

    VkCommandBuffer commandBuffer() {
        return commandBuffer;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    void destroy() {
        vkDestroySemaphore(device.logical(), imageAvailable, null);
        vkDestroySemaphore(device.logical(), renderFinished, null);
        vkDestroyFence(device.logical(), inFlightFence, null);
        vkFreeCommandBuffers(device.logical(), device.commandPool(), commandBuffer);
    }
}
