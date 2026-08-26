package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.rendering.mesh.ArenaMesh;
import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// OcclusionResources
// ===============================================================

/**
 * Owns every buffer and descriptor set the GPU occlusion path consumes, and
 * writes the per-frame candidate metadata the cull compute pass reads.
 *
 * <p>The layout mirrors {@link DeferredFrameResources}: buffers that the CPU
 * rewrites each frame (the candidate metadata) and buffers the GPU rewrites each
 * frame (the two indirect command lists and the draw-count buffer) are duplicated
 * per frame-in-flight, so frame {@code N+1} never races frame {@code N}. The
 * persistent per-chunk visibility buffer is single-instanced: it is genuine
 * cross-frame state, serialized by submission order and compute barriers rather
 * than double-buffered.
 *
 * <p>Descriptor sets come in two groups. The chunk-cull sets (one per frame) bind
 * the buffers, which are stable, plus the Hi-Z sampler, which changes on resize.
 * The Hi-Z build sets (one seed set and one reduce set per mip transition) bind
 * only resolution-dependent image views. Everything image-dependent is rewritten
 * through {@link #refreshHiZBindings(HiZPyramid, long)} after a resize.
 * Package-scoped to the Vulkan backend.
 */
final class OcclusionResources {

    private static final HeliosLog LOG = HeliosLog.of("Occlusion");

    /** Bytes of one candidate metadata record (two vec4 AABB + 4 x 32-bit fields). */
    static final int METADATA_STRIDE = 48;

    /** Bytes of one {@code VkDrawIndexedIndirectCommand} (5 x uint32). */
    static final int INDIRECT_STRIDE = DeferredFrameResources.INDIRECT_CMD_SIZE;

    /** Maximum candidates (and therefore draws) processed in one frame. */
    static final int MAX_DRAWS = DeferredFrameResources.MAX_INDIRECT_DRAWS;

    /** Draw-count buffer: two uints (phase 1, phase 2). */
    static final int COUNT_BYTES = 2 * Integer.BYTES;

    /** Descriptor capacity ceiling for the Hi-Z reduce mip transitions. */
    private static final int MAX_MIPS = 16;

    private final VulkanDevice device;
    private final OcclusionPipelines pipelines;
    private final int framesInFlight;

    private long descriptorPool;

    private final VulkanBuffer[] metadataBuffers;   // host-visible, CPU-written
    private final long[] indirectABuffers;          // device-local, GPU-written
    private final long[] indirectAMemory;
    private final long[] indirectBBuffers;
    private final long[] indirectBMemory;
    private final long[] countBuffers;
    private final long[] countMemory;

    /**
     * Host-visible copies of each frame's draw-count buffer, filled by a transfer
     * at the end of the occlusion pass so the CPU can read back the actual
     * post-occlusion phase-1 and phase-2 draw counts for diagnostics. Read a frame
     * later (after that frame's fence), so the values are a couple of frames stale
     * but never race the GPU.
     */
    private final VulkanBuffer[] countReadback;

    /**
     * Host-visible mirrors of the persistent per-chunk visibility buffer, filled
     * by a transfer copy alongside {@link #countReadback} so residency decisions
     * (not just the on-screen draw-count stat) can read back which resident
     * chunks the GPU occlusion pass actually confirmed hidden. Same staleness
     * discipline as {@link #countReadback}: read a frame later, after that
     * frame's fence, via {@link #isVisible(int, int)}.
     */
    private final VulkanBuffer[] visibilityReadback;

    private long visibilityBuffer;                  // device-local, persistent
    private long visibilityMemory;

    private final long[] cullSets;                  // one per frame
    private long seedSet;
    private final long[] reduceSets;                // one per mip transition

    /** Reused scratch for reading a mesh's world bounds without per-write allocation. */
    private final float[] boundsScratch = new float[6];

    // ===============================================================
    // Construction
    // ===============================================================

    OcclusionResources(VulkanDevice device, OcclusionPipelines pipelines, int framesInFlight) {
        this.device = device;
        this.pipelines = pipelines;
        this.framesInFlight = framesInFlight;

        this.metadataBuffers = new VulkanBuffer[framesInFlight];
        this.indirectABuffers = new long[framesInFlight];
        this.indirectAMemory = new long[framesInFlight];
        this.indirectBBuffers = new long[framesInFlight];
        this.indirectBMemory = new long[framesInFlight];
        this.countBuffers = new long[framesInFlight];
        this.countMemory = new long[framesInFlight];
        this.cullSets = new long[framesInFlight];
        this.reduceSets = new long[MAX_MIPS - 1];
        this.countReadback = new VulkanBuffer[framesInFlight];
        this.visibilityReadback = new VulkanBuffer[framesInFlight];

        long[] indirect;
        for (int i = 0; i < framesInFlight; i++) {
            metadataBuffers[i] = new VulkanBuffer(device,
                    (long) MAX_DRAWS * METADATA_STRIDE, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            countReadback[i] = new VulkanBuffer(device, COUNT_BYTES,
                    VK_BUFFER_USAGE_TRANSFER_DST_BIT);
            visibilityReadback[i] = new VulkanBuffer(device,
                    (long) GeometryArena.MAX_CHUNK_SLOTS * Integer.BYTES,
                    VK_BUFFER_USAGE_TRANSFER_DST_BIT);

            indirect = createDeviceBuffer((long) MAX_DRAWS * INDIRECT_STRIDE,
                    VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            indirectABuffers[i] = indirect[0];
            indirectAMemory[i] = indirect[1];

            indirect = createDeviceBuffer((long) MAX_DRAWS * INDIRECT_STRIDE,
                    VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            indirectBBuffers[i] = indirect[0];
            indirectBMemory[i] = indirect[1];

            long[] count = createDeviceBuffer(COUNT_BYTES,
                    VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                            | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
            countBuffers[i] = count[0];
            countMemory[i] = count[1];
        }

        long[] vis = createDeviceBuffer((long) GeometryArena.MAX_CHUNK_SLOTS * Integer.BYTES,
                VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        this.visibilityBuffer = vis[0];
        this.visibilityMemory = vis[1];
        initVisibility();

        createDescriptorPool();
        allocateSets();
        writeCullBufferBindings();

        LOG.info("Occlusion resources ready ({} frames in flight)", framesInFlight);
    }

    /**
     * Seeds the persistent visibility buffer to "all visible" so a freshly-loaded
     * chunk is drawn in phase 1 on its first frame and only demoted once the Hi-Z
     * test proves it hidden. Starting hidden could drop a genuinely visible chunk
     * for one frame; starting visible cannot.
     */
    private void initVisibility() {
        VulkanTransientCommands.run(device, cmd ->
                vkCmdFillBuffer(cmd, visibilityBuffer, 0,
                        (long) GeometryArena.MAX_CHUNK_SLOTS * Integer.BYTES, 1));
    }

    // ===============================================================
    // Per-Frame Metadata
    // ===============================================================

    /**
     * Writes one candidate chunk's metadata record into the frame's metadata
     * buffer, matching the {@code ChunkMeta} layout the cull shader reads.
     *
     * @param frame the frame-in-flight index.
     * @param index the candidate index within this frame's list.
     * @param mesh  the arena mesh to record.
     */
    void writeCandidate(int frame, int index, ArenaMesh mesh) {
        mesh.worldBounds(boundsScratch);
        ByteBuffer buf = metadataBuffers[frame].mapped();
        int base = index * METADATA_STRIDE;
        buf.putFloat(base, boundsScratch[0]);
        buf.putFloat(base + 4, boundsScratch[1]);
        buf.putFloat(base + 8, boundsScratch[2]);
        buf.putFloat(base + 12, 0.0f);
        buf.putFloat(base + 16, boundsScratch[3]);
        buf.putFloat(base + 20, boundsScratch[4]);
        buf.putFloat(base + 24, boundsScratch[5]);
        buf.putFloat(base + 28, 0.0f);
        buf.putInt(base + 32, mesh.indexCount());
        buf.putInt(base + 36, mesh.firstIndex());
        buf.putInt(base + 40, mesh.vertexOffset());
        buf.putInt(base + 44, mesh.slotId());
    }

    // ===============================================================
    // Descriptor Pool & Sets
    // ===============================================================

    private void createDescriptorPool() {
        try (MemoryStack stack = stackPush()) {
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(3, stack);
            sizes.get(0)
                    .type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(framesInFlight * 5);
            sizes.get(1)
                    .type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(framesInFlight + 1);
            sizes.get(2)
                    .type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                    .descriptorCount(1 + 2 * (MAX_MIPS - 1));

            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(sizes)
                    .maxSets(framesInFlight + 1 + (MAX_MIPS - 1));

            LongBuffer p = stack.mallocLong(1);
            check(vkCreateDescriptorPool(device.logical(), info, null, p),
                    "Creating the occlusion descriptor pool");
            this.descriptorPool = p.get(0);
        }
    }

    private void allocateSets() {
        try (MemoryStack stack = stackPush()) {
            for (int i = 0; i < framesInFlight; i++) {
                cullSets[i] = allocateSet(pipelines.cullSetLayout(), stack);
            }
            this.seedSet = allocateSet(pipelines.seedSetLayout(), stack);
            for (int i = 0; i < reduceSets.length; i++) {
                reduceSets[i] = allocateSet(pipelines.reduceSetLayout(), stack);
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
                "Allocating an occlusion descriptor set");
        return p.get(0);
    }

    /**
     * Writes the stable buffer bindings of every chunk-cull set (metadata,
     * visibility, both indirect lists, and the count buffer). Binding 5, the Hi-Z
     * sampler, is resolution-dependent and written by {@link #refreshHiZBindings}.
     */
    private void writeCullBufferBindings() {
        try (MemoryStack stack = stackPush()) {
            for (int i = 0; i < framesInFlight; i++) {
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(5, stack);
                bufferWrite(writes.get(0), stack, cullSets[i], 0,
                        metadataBuffers[i].handle(), (long) MAX_DRAWS * METADATA_STRIDE);
                bufferWrite(writes.get(1), stack, cullSets[i], 1,
                        visibilityBuffer, (long) GeometryArena.MAX_CHUNK_SLOTS * Integer.BYTES);
                bufferWrite(writes.get(2), stack, cullSets[i], 2,
                        indirectABuffers[i], (long) MAX_DRAWS * INDIRECT_STRIDE);
                bufferWrite(writes.get(3), stack, cullSets[i], 3,
                        indirectBBuffers[i], (long) MAX_DRAWS * INDIRECT_STRIDE);
                bufferWrite(writes.get(4), stack, cullSets[i], 4,
                        countBuffers[i], COUNT_BYTES);
                vkUpdateDescriptorSets(device.logical(), writes, null);
            }
        }
    }

    /**
     * Rewrites every descriptor that references a resolution-dependent image: the
     * Hi-Z build sets (seed depth + storage mips) and the Hi-Z sampler in each
     * cull set. Called at construction and after every G-buffer/Hi-Z recreation.
     *
     * @param hiz       the current Hi-Z pyramid.
     * @param depthView the current G-buffer depth image view.
     */
    void refreshHiZBindings(HiZPyramid hiz, long depthView) {
        try (MemoryStack stack = stackPush()) {
            // Seed set: binding 0 samples scene depth, binding 1 writes Hi-Z mip 0.
            VkWriteDescriptorSet.Buffer seedWrites = VkWriteDescriptorSet.calloc(2, stack);
            imageWrite(seedWrites.get(0), stack, seedSet, 0,
                    VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, hiz.sampler(), depthView,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            imageWrite(seedWrites.get(1), stack, seedSet, 1,
                    VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_NULL_HANDLE, hiz.mipView(0),
                    VK_IMAGE_LAYOUT_GENERAL);
            vkUpdateDescriptorSets(device.logical(), seedWrites, null);

            // Reduce sets: each reads mip i and writes mip i+1.
            int transitions = hiz.mipCount() - 1;
            for (int i = 0; i < transitions; i++) {
                VkWriteDescriptorSet.Buffer w = VkWriteDescriptorSet.calloc(2, stack);
                imageWrite(w.get(0), stack, reduceSets[i], 0,
                        VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_NULL_HANDLE, hiz.mipView(i),
                        VK_IMAGE_LAYOUT_GENERAL);
                imageWrite(w.get(1), stack, reduceSets[i], 1,
                        VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_NULL_HANDLE, hiz.mipView(i + 1),
                        VK_IMAGE_LAYOUT_GENERAL);
                vkUpdateDescriptorSets(device.logical(), w, null);
            }

            // Cull sets: binding 5 samples the whole Hi-Z chain.
            for (int f = 0; f < framesInFlight; f++) {
                VkWriteDescriptorSet.Buffer w = VkWriteDescriptorSet.calloc(1, stack);
                imageWrite(w.get(0), stack, cullSets[f], 5,
                        VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, hiz.sampler(),
                        hiz.sampledView(), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                vkUpdateDescriptorSets(device.logical(), w, null);
            }
        }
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

    private void imageWrite(VkWriteDescriptorSet write, MemoryStack stack,
                            long set, int binding, int type, long sampler, long view, int layout) {
        VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack);
        info.get(0).sampler(sampler).imageView(view).imageLayout(layout);
        write.sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                .dstSet(set).dstBinding(binding)
                .descriptorType(type)
                .descriptorCount(1)
                .pImageInfo(info);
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
                    "Creating an occlusion device buffer");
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
                    "Allocating occlusion device buffer memory");
            long memory = pMemory.get(0);
            vkBindBufferMemory(device.logical(), buffer, memory, 0);
            return new long[]{buffer, memory};
        }
    }

    // ===============================================================
    // Access
    // ===============================================================

    long cullSet(int frame) {
        return cullSets[frame];
    }

    long seedSet() {
        return seedSet;
    }

    long reduceSet(int transition) {
        return reduceSets[transition];
    }

    long indirectA(int frame) {
        return indirectABuffers[frame];
    }

    long indirectB(int frame) {
        return indirectBBuffers[frame];
    }

    long countBuffer(int frame) {
        return countBuffers[frame];
    }

    /**
     * Records a copy of the frame's device-local draw-count buffer into its
     * host-visible readback buffer. Assumes the caller has already made the count
     * buffer's compute writes available to the transfer stage.
     *
     * @param cmd   the open command buffer.
     * @param frame the frame-in-flight index.
     */
    void recordCountReadback(VkCommandBuffer cmd, int frame) {
        try (MemoryStack stack = stackPush()) {
            VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack)
                    .srcOffset(0).dstOffset(0).size(COUNT_BYTES);
            vkCmdCopyBuffer(cmd, countBuffers[frame], countReadback[frame].handle(), region);
        }
    }

    /** @return the frame's last read-back phase-1 draw count (chunks drawn as prior occluders). */
    int phase1Count(int frame) {
        return countReadback[frame].mapped().getInt(0);
    }

    /** @return the frame's last read-back phase-2 draw count (chunks newly visible after Hi-Z). */
    int phase2Count(int frame) {
        return countReadback[frame].mapped().getInt(Integer.BYTES);
    }

    /**
     * Records a copy of the persistent, device-local visibility buffer into its
     * host-visible readback mirror, the same shape as {@link #recordCountReadback}
     * and covered by the same barrier (both follow the compute-write pass). This
     * is what lets the CPU gate chunk residency &mdash; not just the draw list
     * &mdash; on GPU-proven occlusion, mirroring the request-buffer readback the
     * Voxy integration plan describes in Section 4.3.
     *
     * @param cmd   the open command buffer.
     * @param frame the frame-in-flight index.
     */
    void recordVisibilityReadback(VkCommandBuffer cmd, int frame) {
        try (MemoryStack stack = stackPush()) {
            VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack)
                    .srcOffset(0).dstOffset(0)
                    .size((long) GeometryArena.MAX_CHUNK_SLOTS * Integer.BYTES);
            vkCmdCopyBuffer(cmd, visibilityBuffer, visibilityReadback[frame].handle(), region);
        }
    }

    /**
     * Returns the most recently read-back GPU occlusion visibility flag for a
     * chunk slot: {@code true} if the last completed occlusion pass drew it (or
     * the slot is out of range), {@code false} if it was confirmed hidden behind
     * nearer geometry.
     *
     * <p>Carries the same few-frame staleness as {@link #phase1Count}/
     * {@link #phase2Count} &mdash; safe here because a single stale "hidden"
     * reading can only delay an eviction decision, never cause one; eviction
     * requires many consecutive hidden readings (see {@code ChunkRenderer}).
     *
     * @param frame  the frame-in-flight index whose readback to read.
     * @param slotId a resident chunk's occlusion slot id.
     */
    boolean isVisible(int frame, int slotId) {
        if (slotId < 0 || slotId >= GeometryArena.MAX_CHUNK_SLOTS) {
            return true;
        }
        return visibilityReadback[frame].mapped().getInt(slotId * Integer.BYTES) != 0;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    void destroy() {
        for (int i = 0; i < framesInFlight; i++) {
            metadataBuffers[i].destroy();
            countReadback[i].destroy();
            visibilityReadback[i].destroy();
            vkDestroyBuffer(device.logical(), indirectABuffers[i], null);
            vkFreeMemory(device.logical(), indirectAMemory[i], null);
            vkDestroyBuffer(device.logical(), indirectBBuffers[i], null);
            vkFreeMemory(device.logical(), indirectBMemory[i], null);
            vkDestroyBuffer(device.logical(), countBuffers[i], null);
            vkFreeMemory(device.logical(), countMemory[i], null);
        }
        vkDestroyBuffer(device.logical(), visibilityBuffer, null);
        vkFreeMemory(device.logical(), visibilityMemory, null);
        vkDestroyDescriptorPool(device.logical(), descriptorPool, null);
        LOG.info("Occlusion resources destroyed");
    }
}
