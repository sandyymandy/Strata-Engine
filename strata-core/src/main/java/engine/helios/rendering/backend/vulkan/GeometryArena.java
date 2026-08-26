package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.rendering.mesh.MeshData;
import engine.helios.rendering.rendering.mesh.VertexLayout;
import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.system.MemoryStack.stackPush;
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
 * <p>Uploads go through the {@link StagingRing}: bytes are written into a slice of
 * one permanently mapped host-visible buffer and copied into the arena's device-local
 * memory by a batch submitted once per frame and never waited on. A mesh is therefore
 * drawable from the <em>following</em> frame, which is the caller's responsibility to
 * respect. The arena buffer itself is never freed or resized while live, so a freed
 * slot's memory stays valid GPU memory - callers must still defer
 * {@link VulkanArenaMesh#dispose()} past frames in flight so a slot is not reused while
 * an in-flight draw still reads it.
 *
 * <p>Only used on the render thread; not internally synchronized.
 */
final class GeometryArena {

    private static final HeliosLog LOG = HeliosLog.of("GeomArena");

    /** Bytes per vertex in the shared vertex buffer (the fixed Helios layout). */
    static final int VERTEX_STRIDE = VertexLayout.STRIDE_BYTES;

    /** Bytes per index (32-bit indices). */
    static final int INDEX_STRIDE = Integer.BYTES;

    /**
     * Number of distinct occlusion slot ids resident chunks may hold at once.
     * Sized well above the peak arena-resident chunk count (~8k underground) so a
     * fresh upload effectively never fails for lack of a slot; the GPU visibility
     * buffer in {@link OcclusionResources} is sized to match.
     */
    static final int MAX_CHUNK_SLOTS = 131_072;

    private final VulkanDevice device;

    private final long vertexBuffer;
    private final long vertexMemory;
    private final long indexBuffer;
    private final long indexMemory;

    private final GpuAllocator vertexAllocator; // elements = vertices
    private final GpuAllocator indexAllocator;  // elements = indices

    /** Stable dense slot ids for the GPU occlusion visibility buffer. */
    private final ChunkSlotAllocator slotAllocator = new ChunkSlotAllocator(MAX_CHUNK_SLOTS);

    private long totalUploads = 0;
    private long totalFailures = 0;
    private long lastFailureLog = 0;

    /**
     * Where a frame's copies are staged and recorded. One buffer for the whole run,
     * sub-allocated per upload; see {@link StagingRing} for why the per-upload
     * allocation it replaced was the dominant cost of a streaming frame.
     */
    private final StagingRing staging;

    /*
     * Where a streaming frame's time actually goes, split three ways because the
     * three have different fixes: allocating and freeing staging buffers is driver
     * work per upload, mapping and copying is memory bandwidth, and the fence wait is
     * the GPU. Accumulated per batch and reported by uploadStats(); the maxima are
     * kept because streaming cost is a spike, and a mean hides exactly the frame the
     * player noticed.
     */
    private long batchStagingNanos;
    private long batchCopyNanos;
    private long batchWaitNanos;
    private int batchUploads;

    private long lastStagingNanos;
    private long lastCopyNanos;
    private long lastWaitNanos;
    private int lastUploads;

    private long peakStagingNanos;
    private long peakCopyNanos;
    private long peakWaitNanos;
    private int peakUploads;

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
            LOG.info("Geometry arena allocation of {} MB failed; halving and retrying",
                    (wantVertices * VERTEX_STRIDE + wantIndices * INDEX_STRIDE) / (1024 * 1024));
            wantVertices = wantVertices * 3 / 4;
            wantIndices = wantIndices * 3 / 4;
        }

        if (vb == null || ib == null) {
            throw new engine.helios.rendering.util.RenderInitException(
                    "Could not allocate even the minimum geometry arena ("
                            + (MIN_VERTICES * VERTEX_STRIDE / (1024 * 1024)) + " MB); "
                            + "GPU is out of device memory");
        }

        this.vertexBuffer = vb[0];
        this.vertexMemory = vb[1];
        this.indexBuffer = ib[0];
        this.indexMemory = ib[1];
        this.vertexAllocator = new GpuAllocator(wantVertices);
        this.indexAllocator = new GpuAllocator(wantIndices);
        this.staging = new StagingRing(device);

        LOG.info("Chunk geometry arena ready ({} MB vertices, {} MB indices, {} vertex slots)",
                (wantVertices * VERTEX_STRIDE) / (1024 * 1024),
                (wantIndices * INDEX_STRIDE) / (1024 * 1024), wantVertices);
    }

    // ===============================================================
    // Upload / Free
    // ===============================================================

    /**
     * Uploads an indexed mesh into free arena slots.
     *
     * <p>The supplied bounds are the mesh's world-space bounding box; they are
     * carried on the returned handle so the GPU occlusion pass can build a per-chunk
     * draw record without a CPU-side lookup. A conservative (superset) box is safe
     * and can only cause over-drawing, never dropped geometry.
     *
     * @param data the indexed CPU mesh (must have indices; vertices are expected
     *             to already be in world space).
     * @param minX world-space bounding-box minimum X.
     * @param minY world-space bounding-box minimum Y.
     * @param minZ world-space bounding-box minimum Z.
     * @param maxX world-space bounding-box maximum X.
     * @param maxY world-space bounding-box maximum Y.
     * @param maxZ world-space bounding-box maximum Z.
     * @return a handle to the arena slot, or {@code null} if the arena is full, the
     *         slot pool is exhausted, or the mesh is not indexed.
     */
    VulkanArenaMesh upload(MeshData data,
                           float minX, float minY, float minZ,
                           float maxX, float maxY, float maxZ) {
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
        int slotId = slotAllocator.alloc();
        if (slotId == ChunkSlotAllocator.NO_SLOT) {
            vertexAllocator.free(vertexAddr);
            indexAllocator.free(indexAddr);
            recordFailure("slot", vertexCount, indexCount);
            return null;
        }

        if (!recordUpload(vertexAddr * VERTEX_STRIDE, data.vertices(),
                indexAddr * INDEX_STRIDE, data.indices())) {
            /*
             * The frame's staging slot is full. Give the arena space back rather than
             * returning a handle to geometry that was never copied — the caller keeps
             * whatever it is already drawing and this chunk uploads on a later frame.
             */
            vertexAllocator.free(vertexAddr);
            indexAllocator.free(indexAddr);
            slotAllocator.free(slotId);
            recordFailure("staging", vertexCount, indexCount);
            return null;
        }

        totalUploads++;
        return new VulkanArenaMesh(this, vertexAddr, indexAddr, vertexCount, indexCount,
                slotId, minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * Submits and waits on all transfers accumulated by {@link #upload(MeshData)}
     * since the last flush, then releases their staging buffers. Call once per
     * frame after draining the upload queue. The returned arena meshes are safe to
     * draw only after this completes, which the caller guarantees by flushing
     * before the frame records its draw.
     */
    void flushUploads() {
        long submitStart = System.nanoTime();
        if (staging.hasWork()) {
            barrierBeforeDrawing();
        }
        staging.submit();
        batchWaitNanos += System.nanoTime() - submitStart;
        closeBatchMeasurement();
    }

    /**
     * Makes this batch's writes visible to the draws that read them.
     *
     * <p>Without this the arena is written by a transfer and read as vertex and index
     * data with no memory dependency between the two. Submission order alone does not
     * provide one: the transfer and the frame go to the same queue in the right order and
     * the driver is still free to overlap them, so a draw can read a region the copy has
     * not finished writing. The result is geometry assembled from a half-written buffer —
     * triangles reaching across the world, which is what it looked like — and it gets
     * likelier the more a frame uploads, which is why it followed heavy flying.
     *
     * <p>The dependency has to be recorded here rather than waited on, because waiting is
     * what the staging ring exists to avoid. A barrier costs nothing per frame; the fence
     * wait it replaced cost milliseconds.
     */
    private void barrierBeforeDrawing() {
        try (MemoryStack stack = stackPush()) {
            VkBufferMemoryBarrier.Buffer barriers = VkBufferMemoryBarrier.calloc(2, stack);
            barriers.get(0)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(vertexBuffer)
                    .offset(0)
                    .size(VK_WHOLE_SIZE);
            barriers.get(1)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_INDEX_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(indexBuffer)
                    .offset(0)
                    .size(VK_WHOLE_SIZE);

            vkCmdPipelineBarrier(staging.commands(),
                    VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_VERTEX_INPUT_BIT,
                    0, null, barriers, null);
        }
    }

    /**
     * Opens this frame's staging slot, waiting on whatever submission last used it.
     *
     * <p>Call once per frame before any upload. That submission is
     * {@link StagingRing#SLOTS} frames old, so the wait is a formality &mdash; and it
     * is also the guarantee that geometry uploaded on earlier frames has landed, which
     * is what lets the caller start drawing the previous frame's uploads here.
     */
    void beginFrame() {
        long waitStart = System.nanoTime();
        staging.beginFrame();
        batchStagingNanos += System.nanoTime() - waitStart;
    }

    /**
     * Rolls the open batch's timings into the last-frame and peak figures. Called at
     * the end of a flush, which is the only point at which a batch is complete.
     */
    private void closeBatchMeasurement() {
        lastStagingNanos = batchStagingNanos;
        lastCopyNanos = batchCopyNanos;
        lastWaitNanos = batchWaitNanos;
        lastUploads = batchUploads;

        peakStagingNanos = Math.max(peakStagingNanos, batchStagingNanos);
        peakCopyNanos = Math.max(peakCopyNanos, batchCopyNanos);
        peakWaitNanos = Math.max(peakWaitNanos, batchWaitNanos);
        peakUploads = Math.max(peakUploads, batchUploads);

        batchStagingNanos = 0;
        batchCopyNanos = 0;
        batchWaitNanos = 0;
        batchUploads = 0;
    }

    /**
     * @return where the last flushed batch's render-thread time went, and the worst
     *         batch seen so far. Staging is buffer creation and destruction, copy is
     *         map-and-write, wait is the fence.
     */
    String uploadStats() {
        return String.format(
                "n=%d stage=%.2fms copy=%.2fms wait=%.2fms | peak n=%d stage=%.2fms "
                        + "copy=%.2fms wait=%.2fms",
                lastUploads, lastStagingNanos / 1e6, lastCopyNanos / 1e6, lastWaitNanos / 1e6,
                peakUploads, peakStagingNanos / 1e6, peakCopyNanos / 1e6, peakWaitNanos / 1e6);
    }


    private void recordFailure(String which, int vertexCount, int indexCount) {
        totalFailures++;
        // Throttle: log the first failure and then every 256th, with full context.
        if (totalFailures - lastFailureLog >= 256 || lastFailureLog == 0) {
            lastFailureLog = totalFailures;
            LOG.warn("Arena {} full: needed v={} i={}; vertexUse={}% ({}/{}), "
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
        slotAllocator.free(mesh.slotId());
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
        staging.destroy();
        vkDestroyBuffer(device.logical(), vertexBuffer, null);
        vkFreeMemory(device.logical(), vertexMemory, null);
        vkDestroyBuffer(device.logical(), indexBuffer, null);
        vkFreeMemory(device.logical(), indexMemory, null);
        LOG.info("Chunk geometry arena destroyed");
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
    private boolean recordUpload(long vertexDstOffset, ByteBuffer vertexSrc,
                                 long indexDstOffset, ByteBuffer indexSrc) {
        long vSize = vertexSrc.remaining();
        long iSize = indexSrc.remaining();

        long copyStart = System.nanoTime();
        long vSrcOffset = staging.stage(vertexSrc);
        long iSrcOffset = vSrcOffset < 0 ? -1 : staging.stage(indexSrc);
        batchCopyNanos += System.nanoTime() - copyStart;
        if (iSrcOffset < 0) {
            return false;
        }
        batchUploads++;

        try (MemoryStack stack = stackPush()) {
            VkCommandBuffer cmd = staging.commands();

            VkBufferCopy.Buffer vRegion = VkBufferCopy.calloc(1, stack)
                    .srcOffset(vSrcOffset).dstOffset(vertexDstOffset).size(vSize);
            vkCmdCopyBuffer(cmd, staging.buffer(), vertexBuffer, vRegion);

            VkBufferCopy.Buffer iRegion = VkBufferCopy.calloc(1, stack)
                    .srcOffset(iSrcOffset).dstOffset(indexDstOffset).size(iSize);
            vkCmdCopyBuffer(cmd, staging.buffer(), indexBuffer, iRegion);
        }
        return true;
    }
}
