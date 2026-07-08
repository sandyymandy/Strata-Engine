package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.rendering.mesh.GpuMesh;
import engine.helios.rendering.rendering.mesh.MeshData;
import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.memByteBuffer;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// VulkanMesh
// ===============================================================

/**
 * Device-local vertex (and optional index) buffers backing a {@link GpuMesh}.
 *
 * <p>Geometry is uploaded by staging: the CPU bytes are copied into a
 * host-visible staging buffer, then transferred into a device-local buffer via a
 * one-shot command buffer. Device-local memory keeps the hot draw path fast
 * because the GPU reads from its own fastest memory rather than across the bus.
 *
 * <p>The class is package-scoped; Strata Core only ever holds the
 * {@link GpuMesh} interface. Disposal is idempotent and frees all four
 * underlying Vulkan objects (two buffers, two allocations).
 */
final class VulkanMesh implements GpuMesh {

    private static final HeliosLog LOG = HeliosLog.of("Mesh");

    private final VulkanDevice device;

    private long vertexBuffer;
    private long vertexMemory;
    private long indexBuffer;
    private long indexMemory;

    private final int vertexCount;
    private final int indexCount;
    private boolean alive = true;

    // ===============================================================
    // Construction
    // ===============================================================

    VulkanMesh(VulkanDevice device, MeshData data) {
        this.device = device;
        this.vertexCount = data.vertexCount();
        this.indexCount = data.indexCount();

        long[] vb = uploadDeviceLocal(data.vertices(), VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        this.vertexBuffer = vb[0];
        this.vertexMemory = vb[1];

        if (data.isIndexed()) {
            long[] ib = uploadDeviceLocal(data.indices(), VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
            this.indexBuffer = ib[0];
            this.indexMemory = ib[1];
        }

        LOG.debug("Upload", "Uploaded mesh: {} verts, {} indices", vertexCount, indexCount);
    }

    // ===============================================================
    // Staged Upload
    // ===============================================================

    private long[] uploadDeviceLocal(ByteBuffer src, int usage) {
        long size = src.remaining();

        long[] staging = createBuffer(size,
                VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);

        try (MemoryStack stack = stackPush()) {
            PointerBuffer pData = stack.mallocPointer(1);
            vkMapMemory(device.logical(), staging[1], 0, size, 0, pData);
            ByteBuffer mapped = memByteBuffer(pData.get(0), (int) size);
            mapped.put(src.duplicate());
            vkUnmapMemory(device.logical(), staging[1]);
        }

        long[] deviceLocal = createBuffer(size,
                VK_BUFFER_USAGE_TRANSFER_DST_BIT | usage,
                VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);

        copyBuffer(staging[0], deviceLocal[0], size);

        vkDestroyBuffer(device.logical(), staging[0], null);
        vkFreeMemory(device.logical(), staging[1], null);
        return deviceLocal;
    }

    private long[] createBuffer(long size, int usage, int memProps) {
        try (MemoryStack stack = stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(size)
                    .usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);

            LongBuffer pBuffer = stack.mallocLong(1);
            check(vkCreateBuffer(device.logical(), bufferInfo, null, pBuffer),
                    "Creating a mesh buffer");
            long buffer = pBuffer.get(0);

            VkMemoryRequirements memReq = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device.logical(), buffer, memReq);

            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(memReq.size())
                    .memoryTypeIndex(device.findMemoryType(memReq.memoryTypeBits(), memProps));

            LongBuffer pMemory = stack.mallocLong(1);
            check(vkAllocateMemory(device.logical(), allocInfo, null, pMemory),
                    "Allocating mesh buffer memory");
            long memory = pMemory.get(0);
            vkBindBufferMemory(device.logical(), buffer, memory, 0);
            return new long[]{buffer, memory};
        }
    }

    private void copyBuffer(long src, long dst, long size) {
        try (MemoryStack stack = stackPush()) {
            VkCommandBufferAllocateInfo allocInfo = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandPool(device.commandPool())
                    .commandBufferCount(1);

            PointerBuffer pCmd = stack.mallocPointer(1);
            check(vkAllocateCommandBuffers(device.logical(), allocInfo, pCmd),
                    "Allocating a transfer command buffer");
            VkCommandBuffer cmd = new VkCommandBuffer(pCmd.get(0), device.logical());

            VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            vkBeginCommandBuffer(cmd, beginInfo);

            VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack).size(size);
            vkCmdCopyBuffer(cmd, src, dst, region);
            vkEndCommandBuffer(cmd);

            /*
             * Wait on a dedicated transfer fence rather than vkQueueWaitIdle on
             * the graphics queue. Waiting the whole queue idle would stall (and,
             * if issued while a frame's commands are in flight, corrupt) every
             * other submission on it; a per-transfer fence blocks only until this
             * copy completes, which is the sole synchronization this upload needs.
             */
            VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
            LongBuffer pFence = stack.mallocLong(1);
            check(vkCreateFence(device.logical(), fenceInfo, null, pFence),
                    "Creating the mesh transfer fence");
            long fence = pFence.get(0);

            VkSubmitInfo submit = VkSubmitInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .pCommandBuffers(stack.pointers(cmd));
            check(vkQueueSubmit(device.graphicsQueue(), submit, fence),
                    "Submitting the mesh transfer");
            vkWaitForFences(device.logical(), pFence, true, Long.MAX_VALUE);

            vkDestroyFence(device.logical(), fence, null);
            vkFreeCommandBuffers(device.logical(), device.commandPool(), cmd);
        }
    }

    // ===============================================================
    // GpuMesh Contract
    // ===============================================================

    @Override
    public int vertexCount() {
        return vertexCount;
    }

    @Override
    public int indexCount() {
        return indexCount;
    }

    @Override
    public boolean isIndexed() {
        return indexCount > 0;
    }

    @Override
    public boolean isAlive() {
        return alive;
    }

    @Override
    public void dispose() {
        if (!alive) {
            return;
        }
        vkDestroyBuffer(device.logical(), vertexBuffer, null);
        vkFreeMemory(device.logical(), vertexMemory, null);
        if (isIndexed()) {
            vkDestroyBuffer(device.logical(), indexBuffer, null);
            vkFreeMemory(device.logical(), indexMemory, null);
        }
        alive = false;
    }

    // ===============================================================
    // Backend Access
    // ===============================================================

    long vertexBuffer() {
        return vertexBuffer;
    }

    long indexBuffer() {
        return indexBuffer;
    }
}
