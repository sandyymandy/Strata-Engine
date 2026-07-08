package engine.helios.rendering.backend.vulkan;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.memByteBuffer;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// VulkanBuffer
// ===============================================================

/**
 * A host-visible, host-coherent, persistently-mapped GPU buffer used for
 * uniform data that changes every frame.
 *
 * <p>Per-frame uniforms (the camera view-projection, the lighting environment)
 * are small and rewritten each frame, so a device-local buffer with staging
 * would be wasteful. Instead this buffer lives in host-visible coherent memory
 * and stays mapped for its whole lifetime: writing new data is a direct
 * {@link ByteBuffer} put into {@link #mapped()} with no explicit flush.
 *
 * <p>One buffer is allocated per frame-in-flight so the CPU can write frame
 * {@code N+1}'s uniforms while the GPU still reads frame {@code N}'s.
 * Package-scoped to the Vulkan backend.
 */
final class VulkanBuffer {

    private final VulkanDevice device;
    private final long buffer;
    private final long memory;
    private final long sizeBytes;
    private final ByteBuffer mapped;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Allocates a host-visible mapped buffer of the given size and usage.
     *
     * @param device    the owning device.
     * @param sizeBytes the buffer size in bytes.
     * @param usage     the {@code VkBufferUsageFlags} (e.g. uniform buffer bit).
     */
    VulkanBuffer(VulkanDevice device, long sizeBytes, int usage) {
        this.device = device;
        this.sizeBytes = sizeBytes;

        try (MemoryStack stack = stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(sizeBytes)
                    .usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);

            LongBuffer pBuffer = stack.mallocLong(1);
            check(vkCreateBuffer(device.logical(), bufferInfo, null, pBuffer),
                    "Creating a uniform buffer");
            this.buffer = pBuffer.get(0);

            VkMemoryRequirements memReq = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device.logical(), buffer, memReq);

            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(memReq.size())
                    .memoryTypeIndex(device.findMemoryType(memReq.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT
                                    | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT));

            LongBuffer pMemory = stack.mallocLong(1);
            check(vkAllocateMemory(device.logical(), allocInfo, null, pMemory),
                    "Allocating uniform buffer memory");
            this.memory = pMemory.get(0);
            vkBindBufferMemory(device.logical(), buffer, memory, 0);

            PointerBuffer pData = stack.mallocPointer(1);
            check(vkMapMemory(device.logical(), memory, 0, sizeBytes, 0, pData),
                    "Mapping uniform buffer memory");
            this.mapped = memByteBuffer(pData.get(0), (int) sizeBytes);
        }
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the {@code VkBuffer} handle. */
    long handle() {
        return buffer;
    }

    /** @return the buffer size in bytes. */
    long sizeBytes() {
        return sizeBytes;
    }

    /**
     * Returns the persistently-mapped memory as a {@link ByteBuffer}. Callers
     * rewind and write their uniform data here each frame; because the memory is
     * host-coherent, no explicit flush is required.
     *
     * @return the mapped buffer memory.
     */
    ByteBuffer mapped() {
        return mapped;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    /**
     * Unmaps and frees the buffer and its memory. Idempotent is not required;
     * called exactly once during teardown.
     */
    void destroy() {
        vkUnmapMemory(device.logical(), memory);
        vkDestroyBuffer(device.logical(), buffer, null);
        vkFreeMemory(device.logical(), memory, null);
    }
}
