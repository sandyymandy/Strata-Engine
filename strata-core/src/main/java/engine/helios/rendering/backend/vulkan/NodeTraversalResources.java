package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// NodeTraversalResources
// ===============================================================

/**
 * Owns every buffer and descriptor set the LOD node-traversal compute pass
 * consumes, implementing the contract defined by {@code lod/node_traverse.comp}.
 *
 * <p>The traversal walks the octree one breadth-first frontier per dispatch, so
 * its work queue flip-flops: the current frontier is read from one queue buffer
 * and the next is written to the other, swapping roles each iteration. Rather than
 * rebind buffers between dispatches, two descriptor sets are allocated per frame
 * &mdash; {@link #evenSet(int)} binds queue A as input and B as output, and
 * {@link #oddSet(int)} the reverse &mdash; and the pass alternates between them.
 *
 * <p>Buffers the GPU rewrites each frame (the two queues, the render list, the
 * request list, and the shared counts/dispatch-args block) are device-local and
 * duplicated per frame-in-flight so frame {@code N+1} never races frame {@code N},
 * exactly as in {@link OcclusionResources}. The node buffer is host-visible and
 * re-synced from the CPU node mirror each frame ({@link #syncNodes}). The frontier
 * is seeded from the CPU through a small host-visible staging buffer
 * ({@link #writeSeed}/{@link #recordSeed}), and the render/request counts and the
 * request ids are copied back to a host-visible buffer for the one GPU-&gt;CPU sync
 * ({@link #recordReadback}), read a frame later after that frame's fence.
 *
 * <p>The Hi-Z sampler (binding 6) is the only resolution-dependent binding and is
 * (re)written by {@link #refreshHiZBindings} at construction and after each resize.
 * Package-scoped to the Vulkan backend.
 *
 * <p><b>Not yet driven:</b> the per-iteration dispatch orchestration (the pass
 * recorder) is a later increment; this class only allocates and exposes the
 * resources it will bind.
 */
final class NodeTraversalResources {

    private static final HeliosLog LOG = HeliosLog.of("LodTraversal");

    /** Bytes of one node record; must match {@code NodeStore.GPU_STRIDE}. */
    static final int NODE_STRIDE = 16;

    /** Node-buffer capacity in records (a hard GPU cap above the CPU tree's live set). */
    static final int MAX_NODES = 262_144;

    /** Work-queue capacity in node ids; a frontier cannot exceed the node count. */
    static final int MAX_QUEUE = MAX_NODES;

    /** Render-list capacity in indirect draw commands. */
    static final int MAX_RENDER = DeferredFrameResources.MAX_INDIRECT_DRAWS;

    /** Bytes of one {@code VkDrawIndexedIndirectCommand} the render list holds. */
    static final int DRAW_CMD_STRIDE = DeferredFrameResources.INDIRECT_CMD_SIZE;

    /** Draw-params table capacity, indexed by geometry id (an arena slot id). */
    static final int MAX_GEOMETRY = GeometryArena.MAX_CHUNK_SLOTS;

    /** Bytes of one draw-params record {@code {indexCount, firstIndex, vertexOffset, pad}}. */
    static final int DRAW_PARAMS_STRIDE = 4 * Integer.BYTES;

    /** Per-frame build-request cap (throttled, mirroring Voxy's capped request buffer). */
    static final int MAX_REQUESTS = 256;

    /**
     * Maximum node ids the CPU seeds the first frontier with. Sized above the peak
     * resident chunk count, because the first (flat) integration seeds one level-0
     * node per resident chunk as the whole first frontier.
     */
    static final int MAX_SEED = 32_768;

    /** Counts block: 8 uints {@code [queueIn, queueOut, render, request, groupsX, groupsY, groupsZ, pad]}. */
    static final int COUNTS_BYTES = 8 * Integer.BYTES;

    /** Byte offset of {@code renderCount} within the counts block. */
    static final int RENDER_COUNT_OFFSET = 2 * Integer.BYTES;

    /** Byte offset of {@code requestCount} within the counts block. */
    static final int REQUEST_COUNT_OFFSET = 3 * Integer.BYTES;

    private final VulkanDevice device;
    private final NodeTraversalPipelines pipelines;
    private final int framesInFlight;

    private long descriptorPool;

    private final VulkanBuffer[] nodeBuffers;       // host-visible, CPU-written node records
    private final VulkanBuffer[] drawParamsBuffers; // host-visible, CPU-written per-geometry draw params
    private final VulkanBuffer[] seedBuffers;       // host-visible staging: counts seed + top ids
    private final VulkanBuffer[] readbackBuffers;   // host-visible: counts + request ids copied back

    private final long[] queueA;
    private final long[] queueAMemory;
    private final long[] queueB;
    private final long[] queueBMemory;
    private final long[] renderBuffers;
    private final long[] renderMemory;
    private final long[] requestBuffers;
    private final long[] requestMemory;
    private final long[] countBuffers;
    private final long[] countMemory;

    private final long[] evenSets;                  // qin = A, qout = B
    private final long[] oddSets;                   // qin = B, qout = A

    /** Node ids the CPU staged for each frame's first frontier, for {@link #recordSeed}. */
    private final int[] seedCount;

    // ===============================================================
    // Construction
    // ===============================================================

    NodeTraversalResources(VulkanDevice device, NodeTraversalPipelines pipelines, int framesInFlight) {
        this.device = device;
        this.pipelines = pipelines;
        this.framesInFlight = framesInFlight;

        this.nodeBuffers = new VulkanBuffer[framesInFlight];
        this.drawParamsBuffers = new VulkanBuffer[framesInFlight];
        this.seedBuffers = new VulkanBuffer[framesInFlight];
        this.readbackBuffers = new VulkanBuffer[framesInFlight];
        this.queueA = new long[framesInFlight];
        this.queueAMemory = new long[framesInFlight];
        this.queueB = new long[framesInFlight];
        this.queueBMemory = new long[framesInFlight];
        this.renderBuffers = new long[framesInFlight];
        this.renderMemory = new long[framesInFlight];
        this.requestBuffers = new long[framesInFlight];
        this.requestMemory = new long[framesInFlight];
        this.countBuffers = new long[framesInFlight];
        this.countMemory = new long[framesInFlight];
        this.evenSets = new long[framesInFlight];
        this.oddSets = new long[framesInFlight];
        this.seedCount = new int[framesInFlight];

        for (int i = 0; i < framesInFlight; i++) {
            nodeBuffers[i] = new VulkanBuffer(device,
                    (long) MAX_NODES * NODE_STRIDE, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            drawParamsBuffers[i] = new VulkanBuffer(device,
                    (long) MAX_GEOMETRY * DRAW_PARAMS_STRIDE, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            seedBuffers[i] = new VulkanBuffer(device,
                    COUNTS_BYTES + (long) MAX_SEED * Integer.BYTES,
                    VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            readbackBuffers[i] = new VulkanBuffer(device,
                    COUNTS_BYTES + (long) MAX_REQUESTS * Integer.BYTES,
                    VK_BUFFER_USAGE_TRANSFER_DST_BIT);

            long[] qa = createDeviceBuffer((long) MAX_QUEUE * Integer.BYTES,
                    VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
            queueA[i] = qa[0];
            queueAMemory[i] = qa[1];

            long[] qb = createDeviceBuffer((long) MAX_QUEUE * Integer.BYTES,
                    VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
            queueB[i] = qb[0];
            queueBMemory[i] = qb[1];

            long[] render = createDeviceBuffer((long) MAX_RENDER * DRAW_CMD_STRIDE,
                    VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT);
            renderBuffers[i] = render[0];
            renderMemory[i] = render[1];

            long[] request = createDeviceBuffer((long) MAX_REQUESTS * Integer.BYTES,
                    VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            requestBuffers[i] = request[0];
            requestMemory[i] = request[1];

            long[] counts = createDeviceBuffer(COUNTS_BYTES,
                    VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT
                            | VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            countBuffers[i] = counts[0];
            countMemory[i] = counts[1];
        }

        createDescriptorPool();
        allocateSets();
        writeBufferBindings();

        LOG.info("Node-traversal resources ready ({} frames in flight)", framesInFlight);
    }

    // ===============================================================
    // Per-Frame CPU Feeds
    // ===============================================================

    /**
     * Re-syncs the GPU node buffer from the CPU node mirror by copying the live
     * record range. Full-range for simplicity; a dirty-range copy is a later
     * optimisation.
     *
     * @param frame     the frame-in-flight index.
     * @param mirror    the CPU node mirror (16 bytes per node).
     * @param nodeCount the number of node records to copy (the store's high-water mark).
     */
    void syncNodes(int frame, ByteBuffer mirror, int nodeCount) {
        int bytes = Math.min(nodeCount, MAX_NODES) * NODE_STRIDE;
        ByteBuffer dst = nodeBuffers[frame].mapped();
        ByteBuffer src = mirror.duplicate();
        src.position(0).limit(bytes);
        dst.position(0);
        dst.put(src);
    }

    /**
     * Writes one geometry's draw parameters into the frame's draw-params table, so
     * the traversal shader can turn a leaf's geometry id into an indirect draw
     * command. Indexed by the arena slot id the node stores as its geometry id.
     *
     * @param frame        the frame-in-flight index.
     * @param geometryId   the geometry (arena slot) id.
     * @param indexCount   the mesh's index count.
     * @param firstIndex   the mesh's first index into the shared arena index buffer.
     * @param vertexOffset the mesh's base vertex in the shared arena vertex buffer.
     */
    void setDrawParams(int frame, int geometryId, int indexCount, int firstIndex, int vertexOffset) {
        if (geometryId < 0 || geometryId >= MAX_GEOMETRY) {
            return;
        }
        ByteBuffer buf = drawParamsBuffers[frame].mapped();
        int base = geometryId * DRAW_PARAMS_STRIDE;
        buf.putInt(base, indexCount);
        buf.putInt(base + 4, firstIndex);
        buf.putInt(base + 8, vertexOffset);
        buf.putInt(base + 12, 0);
    }

    /** Clears a geometry's draw params (index count 0), so a freed slot never draws. */
    void clearDrawParams(int frame, int geometryId) {
        setDrawParams(frame, geometryId, 0, 0, 0);
    }

    /**
     * Stages the first frontier: the counts seed (frontier size + initial indirect
     * dispatch groups) followed by the top-level node ids. Applied to the GPU
     * buffers by {@link #recordSeed}.
     *
     * @param frame    the frame-in-flight index.
     * @param topNodes the top node ids to seed.
     * @param count    how many entries of {@code topNodes} to use.
     */
    void writeSeed(int frame, int[] topNodes, int count) {
        int n = Math.min(count, MAX_SEED);
        seedCount[frame] = n;
        ByteBuffer buf = seedBuffers[frame].mapped();
        buf.putInt(0, n);                          // queueInCount
        buf.putInt(4, 0);                          // queueOutCount
        buf.putInt(8, 0);                          // renderCount
        buf.putInt(12, 0);                         // requestCount
        buf.putInt(16, (n + 63) / 64);             // groupsX for the first dispatch
        buf.putInt(20, 1);                         // groupsY
        buf.putInt(24, 1);                         // groupsZ
        buf.putInt(28, 0);                         // pad
        for (int i = 0; i < n; i++) {
            buf.putInt(COUNTS_BYTES + i * Integer.BYTES, topNodes[i]);
        }
    }

    /**
     * Records the copies that apply a staged seed: the counts block into the
     * frame's counts buffer, and the top node ids into queue A (the first
     * frontier). The caller barriers this transfer before the first dispatch.
     *
     * @param cmd   the open command buffer.
     * @param frame the frame-in-flight index.
     */
    void recordSeed(VkCommandBuffer cmd, int frame) {
        try (MemoryStack stack = stackPush()) {
            VkBufferCopy.Buffer countsRegion = VkBufferCopy.calloc(1, stack)
                    .srcOffset(0).dstOffset(0).size(COUNTS_BYTES);
            vkCmdCopyBuffer(cmd, seedBuffers[frame].handle(), countBuffers[frame], countsRegion);

            int ids = seedCount[frame];
            if (ids > 0) {
                VkBufferCopy.Buffer idRegion = VkBufferCopy.calloc(1, stack)
                        .srcOffset(COUNTS_BYTES).dstOffset(0).size((long) ids * Integer.BYTES);
                vkCmdCopyBuffer(cmd, seedBuffers[frame].handle(), queueA[frame], idRegion);
            }
        }
    }

    /**
     * Records the one GPU-&gt;CPU sync: the frame's counts block and its request-id
     * list are copied into the host-visible readback buffer, to be read after the
     * frame's fence via {@link #renderCount}/{@link #requestCount}/{@link #requestNode}.
     *
     * @param cmd   the open command buffer.
     * @param frame the frame-in-flight index.
     */
    void recordReadback(VkCommandBuffer cmd, int frame) {
        try (MemoryStack stack = stackPush()) {
            VkBufferCopy.Buffer countsRegion = VkBufferCopy.calloc(1, stack)
                    .srcOffset(0).dstOffset(0).size(COUNTS_BYTES);
            vkCmdCopyBuffer(cmd, countBuffers[frame], readbackBuffers[frame].handle(), countsRegion);

            VkBufferCopy.Buffer requestRegion = VkBufferCopy.calloc(1, stack)
                    .srcOffset(0).dstOffset(COUNTS_BYTES).size((long) MAX_REQUESTS * Integer.BYTES);
            vkCmdCopyBuffer(cmd, requestBuffers[frame], readbackBuffers[frame].handle(), requestRegion);
        }
    }

    /** @return the frame's read-back render-list length (clamped to {@link #MAX_RENDER} when drawn). */
    int renderCount(int frame) {
        return readbackBuffers[frame].mapped().getInt(RENDER_COUNT_OFFSET);
    }

    /** @return the frame's read-back build-request count (may exceed {@link #MAX_REQUESTS}; excess was dropped). */
    int requestCount(int frame) {
        return readbackBuffers[frame].mapped().getInt(REQUEST_COUNT_OFFSET);
    }

    /**
     * Reads back one requested node id.
     *
     * @param frame the frame-in-flight index.
     * @param index the request index, {@code [0, min(requestCount, MAX_REQUESTS))}.
     * @return the node id the GPU asked the CPU to build.
     */
    int requestNode(int frame, int index) {
        return readbackBuffers[frame].mapped().getInt(COUNTS_BYTES + index * Integer.BYTES);
    }

    // ===============================================================
    // Descriptor Pool & Sets
    // ===============================================================

    private void createDescriptorPool() {
        try (MemoryStack stack = stackPush()) {
            int sets = framesInFlight * 2; // even + odd per frame
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(2, stack);
            sizes.get(0)
                    .type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(sets * 7);
            sizes.get(1)
                    .type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(sets);

            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(sizes)
                    .maxSets(sets);

            LongBuffer p = stack.mallocLong(1);
            check(vkCreateDescriptorPool(device.logical(), info, null, p),
                    "Creating the node-traversal descriptor pool");
            this.descriptorPool = p.get(0);
        }
    }

    private void allocateSets() {
        try (MemoryStack stack = stackPush()) {
            for (int i = 0; i < framesInFlight; i++) {
                evenSets[i] = allocateSet(pipelines.setLayout(), stack);
                oddSets[i] = allocateSet(pipelines.setLayout(), stack);
            }
        }
    }

    private long allocateSet(long layout, MemoryStack stack) {
        VkDescriptorSetAllocateInfo info = VkDescriptorSetAllocateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                .descriptorPool(descriptorPool)
                .pSetLayouts(stack.longs(layout));
        LongBuffer p = stack.mallocLong(1);
        check(vkAllocateDescriptorSets(device.logical(), info, p),
                "Allocating a node-traversal descriptor set");
        return p.get(0);
    }

    /**
     * Writes the stable buffer bindings (0..5) of both the even and odd set of
     * every frame. The even set binds queue A as input and B as output; the odd
     * set swaps them, which is the whole flip-flop mechanism. Binding 6, the Hi-Z
     * sampler, is resolution-dependent and written by {@link #refreshHiZBindings}.
     */
    private void writeBufferBindings() {
        try (MemoryStack stack = stackPush()) {
            for (int i = 0; i < framesInFlight; i++) {
                writeSet(stack, evenSets[i], i, queueA[i], queueB[i]);
                writeSet(stack, oddSets[i], i, queueB[i], queueA[i]);
            }
        }
    }

    private void writeSet(MemoryStack stack, long set, int frame, long queueIn, long queueOut) {
        VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(7, stack);
        bufferWrite(writes.get(0), stack, set, 0, nodeBuffers[frame].handle(),
                (long) MAX_NODES * NODE_STRIDE);
        bufferWrite(writes.get(1), stack, set, 1, queueIn, (long) MAX_QUEUE * Integer.BYTES);
        bufferWrite(writes.get(2), stack, set, 2, queueOut, (long) MAX_QUEUE * Integer.BYTES);
        bufferWrite(writes.get(3), stack, set, 3, renderBuffers[frame], (long) MAX_RENDER * DRAW_CMD_STRIDE);
        bufferWrite(writes.get(4), stack, set, 4, requestBuffers[frame], (long) MAX_REQUESTS * Integer.BYTES);
        bufferWrite(writes.get(5), stack, set, 5, countBuffers[frame], COUNTS_BYTES);
        bufferWrite(writes.get(6), stack, set, 6, drawParamsBuffers[frame].handle(),
                (long) MAX_GEOMETRY * DRAW_PARAMS_STRIDE);
        vkUpdateDescriptorSets(device.logical(), writes, null);
    }

    /**
     * (Re)writes the Hi-Z sampler binding (6) of every set. Called at construction
     * and after every G-buffer/Hi-Z recreation.
     *
     * @param hiz the current Hi-Z pyramid.
     */
    void refreshHiZBindings(HiZPyramid hiz) {
        try (MemoryStack stack = stackPush()) {
            for (int i = 0; i < framesInFlight; i++) {
                writeHiZ(stack, evenSets[i], hiz);
                writeHiZ(stack, oddSets[i], hiz);
            }
        }
    }

    private void writeHiZ(MemoryStack stack, long set, HiZPyramid hiz) {
        VkWriteDescriptorSet.Buffer w = VkWriteDescriptorSet.calloc(1, stack);
        VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack);
        info.get(0).sampler(hiz.sampler()).imageView(hiz.sampledView())
                .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        w.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                .dstSet(set).dstBinding(7)
                .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                .descriptorCount(1)
                .pImageInfo(info);
        vkUpdateDescriptorSets(device.logical(), w, null);
    }

    private void bufferWrite(VkWriteDescriptorSet write, MemoryStack stack,
                             long set, int binding, long buffer, long range) {
        VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack);
        info.get(0).buffer(buffer).offset(0).range(range);
        write.sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                .dstSet(set).dstBinding(binding)
                .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(1)
                .pBufferInfo(info);
    }

    // ===============================================================
    // Device Buffer Helper
    // ===============================================================

    private long[] createDeviceBuffer(long size, int usage) {
        try (MemoryStack stack = stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(size)
                    .usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);

            LongBuffer pBuffer = stack.mallocLong(1);
            check(vkCreateBuffer(device.logical(), bufferInfo, null, pBuffer),
                    "Creating a node-traversal device buffer");
            long buffer = pBuffer.get(0);

            VkMemoryRequirements memReq = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device.logical(), buffer, memReq);

            VkMemoryAllocateInfo allocInfo = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(memReq.size())
                    .memoryTypeIndex(device.findMemoryType(memReq.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT));

            LongBuffer pMemory = stack.mallocLong(1);
            check(vkAllocateMemory(device.logical(), allocInfo, null, pMemory),
                    "Allocating node-traversal device buffer memory");
            long memory = pMemory.get(0);
            vkBindBufferMemory(device.logical(), buffer, memory, 0);
            return new long[]{buffer, memory};
        }
    }

    // ===============================================================
    // Access
    // ===============================================================

    long evenSet(int frame) {
        return evenSets[frame];
    }

    long oddSet(int frame) {
        return oddSets[frame];
    }

    long countBuffer(int frame) {
        return countBuffers[frame];
    }

    long renderBuffer(int frame) {
        return renderBuffers[frame];
    }

    /** @return the frame's node buffer mapped memory, for {@link #syncNodes} callers that write directly. */
    ByteBuffer nodeMirror(int frame) {
        return nodeBuffers[frame].mapped();
    }

    /** Byte offset of {@code renderCount} within the counts buffer, for the indirect-count draw. */
    static int renderCountOffset() {
        return RENDER_COUNT_OFFSET;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    void destroy() {
        for (int i = 0; i < framesInFlight; i++) {
            nodeBuffers[i].destroy();
            drawParamsBuffers[i].destroy();
            seedBuffers[i].destroy();
            readbackBuffers[i].destroy();
            vkDestroyBuffer(device.logical(), queueA[i], null);
            vkFreeMemory(device.logical(), queueAMemory[i], null);
            vkDestroyBuffer(device.logical(), queueB[i], null);
            vkFreeMemory(device.logical(), queueBMemory[i], null);
            vkDestroyBuffer(device.logical(), renderBuffers[i], null);
            vkFreeMemory(device.logical(), renderMemory[i], null);
            vkDestroyBuffer(device.logical(), requestBuffers[i], null);
            vkFreeMemory(device.logical(), requestMemory[i], null);
            vkDestroyBuffer(device.logical(), countBuffers[i], null);
            vkFreeMemory(device.logical(), countMemory[i], null);
        }
        vkDestroyDescriptorPool(device.logical(), descriptorPool, null);
        LOG.info("Node-traversal resources destroyed");
    }
}
