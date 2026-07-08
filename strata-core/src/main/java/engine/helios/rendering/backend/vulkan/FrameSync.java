package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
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
 *   <li>an <b>image-available</b> semaphore (acquire &rarr; geometry pass),</li>
 *   <li>an <b>in-flight fence</b> that the CPU waits on before reusing the slot,</li>
 *   <li>a reusable primary command buffer.</li>
 * </ul>
 *
 * <p>The fence is created pre-signaled so the very first frame does not deadlock
 * waiting on work that never ran.
 *
 * <p>Note that the <em>render-finished</em> semaphore is deliberately <em>not</em>
 * owned here. Presentation completion is bound to a swapchain image, not to a
 * frame-in-flight slot, so signalling a per-slot semaphore can reuse it while a
 * prior present against a different image is still pending
 * ({@code VUID-vkQueueSubmit-pSignalSemaphores-00067}). The backend therefore
 * keeps one render-finished semaphore <em>per swapchain image</em>, indexed by
 * the acquired image index. Package-scoped to the Vulkan backend.
 */
final class FrameSync {

    private static final HeliosLog LOG = HeliosLog.of("Frame");

    private final VulkanDevice device;

    private final long imageAvailable;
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
        vkDestroyFence(device.logical(), inFlightFence, null);
        vkFreeCommandBuffers(device.logical(), device.commandPool(), commandBuffer);
    }
}
