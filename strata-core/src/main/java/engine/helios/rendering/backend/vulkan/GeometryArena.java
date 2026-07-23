package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.rendering.mesh.MeshData;
import engine.helios.rendering.rendering.mesh.VertexLayout;
import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.memByteBuffer;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// GeometryArena
// ===============================================================

/**
 * One shared, device-local vertex buffer and one shared index buffer holding the
 * geometry of every chunk at once, sub-allocated by a pair of
 * {@link GpuAllocator GpuAllocators}.
 *
 * <p>This is the foundation of the indirect draw path (Phase 2a of the Voxy
 * integration plan). Instead of allocating a separate pair of buffers per chunk
 * and binding them per draw, a chunk mesh is uploaded into a slot of these two
 * big buffers; the renderer then binds the arena once and draws the whole
 * visible set through indexed indirect commands built from each chunk's slot.
 * This collapses thousands of per-frame buffer binds into one and removes the
 * per-chunk buffer allocation entirely.
 *
 * <p>Uploads use the same staging discipline as {@link VulkanMesh}: bytes are
 * copied into a transient host-visible staging buffer, then transferred into the
 * arena's device-local memory at the slot's byte offset, synchronized by a
 * dedicated per-transfer fence. The arena buffer itself is never freed or
 * resized while live, so a freed slot's memory stays valid GPU memory - callers
 * must still defer {@link VulkanArenaMesh#dispose()} past frames in flight so a
 * slot is not reused while an in-flight draw still reads it.
 *
 * <p>Only used on the render thread; not internally synchronized.
 */
final class GeometryArena {

    private static final HeliosLog LOG = HeliosLog.of("GeomArena");

    /** Bytes per vertex in the shared vertex buffer (the fixed Helios layout). */
    static final int VERTEX_STRIDE = VertexLayout.STRIDE_BYTES;

    /** Bytes per index (32-bit indices). */
    static final int INDEX_STRIDE = Integer.BYTES;

    private final VulkanDevice device;

    private final long vertexBuffer;
    private final long vertexMemory;
    private final long indexBuffer;
    private final long indexMemory;

    private final GpuAllocator vertexAllocator; // elements = vertices
    private final GpuAllocator indexAllocator;  // elements = indices

    private long totalUploads = 0;
    private long totalFailures = 0;
    private long lastFailureLog = 0;

    /**
     * Open batch of transfers accumulated since the last {@link #flushUploads()}.
     * All of a frame's chunk copies are recorded into one command buffer and
     * completed with a single fence wait, instead of one submit+wait per chunk,
     * which is the dominant cost during heavy streaming. Render-thread only.
     */
    private VkCommandBuffer batchCmd;
    private final List<long[]> batchStaging = new ArrayList<>();

    // ===============================================================
    // Construction
    // ===============================================================

    /** Smallest arena vertex capacity to accept before giving up entirely. */
    private static final long MIN_VERTICES = 2_000_000L;

    /**
     * Allocates the two device-local arena buffers, degrading gracefully under
     * VRAM pressure. The requested capacity is sized for the full working set, but
     * a GPU that cannot spare that much device memory should not fail to boot &mdash;
     * so if either buffer allocation fails, both capacities are scaled down (keeping
     * their index-to-vertex ratio) and retried, down to {@link #MIN_VERTICES}. The
     * arena then holds fewer chunks (some may render as holes) rather than crashing.
     *
     * @param device      the owning device.
     * @param maxVertices desired vertex capacity of the shared vertex buffer.
     * @param maxIndices  desired index capacity of the shared index buffer.
     */
    GeometryArena(VulkanDevice device, long maxVertices, long maxIndices) {
        this.device = device;

        long wantVertices = maxVertices;
        long wantIndices = maxIndices;
        long[] vb = null;
        long[] ib = null;

        while (wantVertices >= MIN_VERTICES) {
            vb = tryCreateDeviceBuffer(wantVertices * VERTEX_STRIDE,
                    VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
            if (vb != null) {
                ib = tryCreateDeviceBuffer(wantIndices * INDEX_STRIDE,
                        VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
                if (ib != null) {
                    break; // both allocated
                }
                // Vertex succeeded but index failed: release the vertex buffer and shrink.
                vkDestroyBuffer(device.logical(), vb[0], null);
                vkFreeMemory(device.logical(), vb[1], null);
                vb = null;
            }
            LOG.status("Retry", "Geometry arena allocation of {} MB failed; halving and retrying",
                    (wantVertices * VERTEX_STRIDE + wantIndices * INDEX_STRIDE) / (1024 * 1024));
            wantVertices = wantVertices * 3 / 4;
            wantIndices = wantIndices * 3 / 4;
        }

        if (vb == null || ib == null) {
            throw new engine.helios.rendering.util.RenderInitException(
                    "[GeomArena] - Error - Could not allocate even the minimum geometry arena ("
                            + (MIN_VERTICES * VERTEX_STRIDE / (1024 * 1024)) + " MB); "
                            + "GPU is out of device memory");
        }

        this.vertexBuffer = vb[0];
        this.vertexMemory = vb[1];
        this.indexBuffer = ib[0];
        this.indexMemory = ib[1];
        this.vertexAllocator = new GpuAllocator(wantVertices);
        this.indexAllocator = new GpuAllocator(wantIndices);

        LOG.status("Init", "Chunk geometry arena ready ({} MB vertices, {} MB indices, {} vertex slots)",
                (wantVertices * VERTEX_STRIDE) / (1024 * 1024),
                (wantIndices * INDEX_STRIDE) / (1024 * 1024), wantVertices);
    }

    // ===============================================================
    // Upload / Free
    // ===============================================================

    /**
     * Uploads an indexed mesh into free arena slots.
     *
     * @param data the indexed CPU mesh (must have indices; vertices are expected
     *             to already be in world space).
     * @return a handle to the arena slot, or {@code null} if the arena is full or
     *         the mesh is not indexed.
     */
    VulkanArenaMesh upload(MeshData data) {
        if (!data.isIndexed() || data.indexCount() <= 0 || data.vertexCount() <= 0) {
            return null;
        }
        int vertexCount = data.vertexCount();
        int indexCount = data.indexCount();

        long vertexAddr = vertexAllocator.alloc(vertexCount);
        if (vertexAddr == GpuAllocator.NO_SPACE) {
            recordFailure("vertex", vertexCount, indexCount);
            return null;
        }
        long indexAddr = indexAllocator.alloc(indexCount);
        if (indexAddr == GpuAllocator.NO_SPACE) {
            vertexAllocator.free(vertexAddr);
            recordFailure("index", vertexCount, indexCount);
            return null;
        }

        recordUpload(vertexAddr * VERTEX_STRIDE, data.vertices(),
                indexAddr * INDEX_STRIDE, data.indices());

        totalUploads++;
        return new VulkanArenaMesh(this, vertexAddr, indexAddr, vertexCount, indexCount);
    }

    /**
     * Submits and waits on all transfers accumulated by {@link #upload(MeshData)}
     * since the last flush, then releases their staging buffers. Call once per
     * frame after draining the upload queue. The returned arena meshes are safe to
     * draw only after this completes, which the caller guarantees by flushing
     * before the frame records its draw.
     */
    void flushUploads() {
        if (batchCmd == null) {
            return;
        }
        vkEndCommandBuffer(batchCmd);
        try (MemoryStack stack = stackPush()) {
            VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
            LongBuffer pFence = stack.mallocLong(1);
            check(vkCreateFence(device.logical(), fenceInfo, null, pFence),
                    "Creating the arena batch fence");
            long fence = pFence.get(0);

            VkSubmitInfo submit = VkSubmitInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .pCommandBuffers(stack.pointers(batchCmd));
            check(vkQueueSubmit(device.graphicsQueue(), submit, fence),
                    "Submitting the arena batch");
            vkWaitForFences(device.logical(), pFence, true, Long.MAX_VALUE);
            vkDestroyFence(device.logical(), fence, null);
        }
        vkFreeCommandBuffers(device.logical(), device.commandPool(), batchCmd);
        batchCmd = null;
        releaseBatchStaging();
    }

    private void releaseBatchStaging() {
        for (long[] s : batchStaging) {
            vkDestroyBuffer(device.logical(), s[0], null);
            vkFreeMemory(device.logical(), s[1], null);
        }
        batchStaging.clear();
    }

    private void recordFailure(String which, int vertexCount, int indexCount) {
        totalFailures++;
        // Throttle: log the first failure and then every 256th, with full context.
        if (totalFailures - lastFailureLog >= 256 || lastFailureLog == 0) {
            lastFailureLog = totalFailures;
            LOG.status("Full", "Arena {} full: needed v={} i={}; vertexUse={}% ({}/{}), "
                            + "indexUse={}% ({}/{}); uploads={} failures={}",
                    which, vertexCount, indexCount,
                    String.format("%.1f", vertexAllocator.usage() * 100),
                    vertexAllocator.used(), vertexAllocator.capacity(),
                    String.format("%.1f", indexAllocator.usage() * 100),
                    indexAllocator.used(), indexAllocator.capacity(),
                    totalUploads, totalFailures);
        }
    }

    long totalUploads() {
        return totalUploads;
    }

    long totalFailures() {
        return totalFailures;
    }

    /**
     * Returns a mesh's slots to the allocators. Called from
     * {@link VulkanArenaMesh#dispose()} after the caller's frame-deferral window.
     */
    void free(VulkanArenaMesh mesh) {
        vertexAllocator.free(mesh.vertexAddr());
        indexAllocator.free(mesh.indexAddr());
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

    float vertexUsage() {
        return vertexAllocator.usage();
    }

    float indexUsage() {
        return indexAllocator.usage();
    }

    /** @return a one-line human-readable snapshot of arena occupancy for diagnostics. */
    String stats() {
        return String.format("vtx=%.1f%%(%d/%d) idx=%.1f%%(%d/%d) uploads=%d fails=%d",
                vertexAllocator.usage() * 100, vertexAllocator.used(), vertexAllocator.capacity(),
                indexAllocator.usage() * 100, indexAllocator.used(), indexAllocator.capacity(),
                totalUploads, totalFailures);
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    void destroy() {
        // Release any batch that was never flushed (the caller has waited idle).
        if (batchCmd != null) {
            vkFreeCommandBuffers(device.logical(), device.commandPool(), batchCmd);
            batchCmd = null;
        }
        releaseBatchStaging();
        vkDestroyBuffer(device.logical(), vertexBuffer, null);
        vkFreeMemory(device.logical(), vertexMemory, null);
        vkDestroyBuffer(device.logical(), indexBuffer, null);
        vkFreeMemory(device.logical(), indexMemory, null);
        LOG.status("Shutdown", "Chunk geometry arena destroyed");
    }

    // ===============================================================
    // Vulkan Helpers (mirrors VulkanMesh's staging discipline)
    // ===============================================================

    /**
     * Attempts to create a device-local buffer + memory of the given size without
     * throwing on failure.
     *
     * @return {@code {buffer, memory}}, or {@code null} if creation or allocation
     *         failed (e.g. out of device memory), with any partial object cleaned up.
     */
    private long[] tryCreateDeviceBuffer(long size, int usage) {
        try (MemoryStack stack = stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(size)
                    .usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);

            LongBuffer pBuffer = stack.mallocLong(1);
            if (vkCreateBuffer(device.logical(), bufferInfo, null, pBuffer) != VK_SUCCESS) {
                return null;
            }
            long buffer = pBuffer.get(0);

            VkMemoryRequirements memReq = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device.logical(), buffer, memReq);

            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(memReq.size())
                    .memoryTypeIndex(device.findMemoryType(memReq.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));

            LongBuffer pMemory = stack.mallocLong(1);
            if (vkAllocateMemory(device.logical(), allocInfo, null, pMemory) != VK_SUCCESS) {
                vkDestroyBuffer(device.logical(), buffer, null);
                return null;
            }
            long memory = pMemory.get(0);
            vkBindBufferMemory(device.logical(), buffer, memory, 0);
            return new long[]{buffer, memory};
        }
    }

    /**
     * Stages a chunk's vertex and index bytes and records the two copies into the
     * open batch command buffer (beginning one if needed). The transfer is not
     * submitted here; the whole batch is submitted and waited on once by
     * {@link #flushUploads()}. The staging buffers are retained until then.
     */
    private void recordUpload(long vertexDstOffset, ByteBuffer vertexSrc,
                             long indexDstOffset, ByteBuffer indexSrc) {
        long vSize = vertexSrc.remaining();
        long iSize = indexSrc.remaining();

        long[] vStaging = createStagingBuffer(vSize);
        long[] iStaging = createStagingBuffer(iSize);

        try (MemoryStack stack = stackPush()) {
            PointerBuffer pData = stack.mallocPointer(1);
            vkMapMemory(device.logical(), vStaging[1], 0, vSize, 0, pData);
            memByteBuffer(pData.get(0), (int) vSize).put(vertexSrc.duplicate());
            vkUnmapMemory(device.logical(), vStaging[1]);

            vkMapMemory(device.logical(), iStaging[1], 0, iSize, 0, pData);
            memByteBuffer(pData.get(0), (int) iSize).put(indexSrc.duplicate());
            vkUnmapMemory(device.logical(), iStaging[1]);

            ensureBatch(stack);

            VkBufferCopy.Buffer vRegion = VkBufferCopy.calloc(1, stack)
                    .srcOffset(0).dstOffset(vertexDstOffset).size(vSize);
            vkCmdCopyBuffer(batchCmd, vStaging[0], vertexBuffer, vRegion);

            VkBufferCopy.Buffer iRegion = VkBufferCopy.calloc(1, stack)
                    .srcOffset(0).dstOffset(indexDstOffset).size(iSize);
            vkCmdCopyBuffer(batchCmd, iStaging[0], indexBuffer, iRegion);
        }

        batchStaging.add(vStaging);
        batchStaging.add(iStaging);
    }

    /** Allocates and begins the batch command buffer if one is not already open. */
    private void ensureBatch(MemoryStack stack) {
        if (batchCmd != null) {
            return;
        }
        VkCommandBufferAllocateInfo allocInfo = VkCommandBufferAllocateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                .commandPool(device.commandPool())
                .commandBufferCount(1);
        PointerBuffer pCmd = stack.mallocPointer(1);
        check(vkAllocateCommandBuffers(device.logical(), allocInfo, pCmd),
                "Allocating the arena batch command buffer");
        batchCmd = new VkCommandBuffer(pCmd.get(0), device.logical());

        VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
        vkBeginCommandBuffer(batchCmd, beginInfo);
    }

    private long[] createStagingBuffer(long size) {
        try (MemoryStack stack = stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(size)
                    .usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);

            LongBuffer pBuffer = stack.mallocLong(1);
            check(vkCreateBuffer(device.logical(), bufferInfo, null, pBuffer),
                    "Creating a geometry staging buffer");
            long buffer = pBuffer.get(0);

            VkMemoryRequirements memReq = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device.logical(), buffer, memReq);

            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(memReq.size())
                    .memoryTypeIndex(device.findMemoryType(memReq.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT));

            LongBuffer pMemory = stack.mallocLong(1);
            check(vkAllocateMemory(device.logical(), allocInfo, null, pMemory),
                    "Allocating geometry staging memory");
            long memory = pMemory.get(0);
            vkBindBufferMemory(device.logical(), buffer, memory, 0);
            return new long[]{buffer, memory};
        }
    }

}
