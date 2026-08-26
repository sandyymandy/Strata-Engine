package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkSubmitInfo;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.memByteBuffer;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// StagingRing
// ===============================================================

/**
 * The host-visible memory chunk geometry passes through on its way to the arena,
 * allocated once and reused forever.
 *
 * <p>It replaces a pair of {@code vkCreateBuffer} + {@code vkAllocateMemory} calls per
 * upload, which measurement put at roughly 0.46ms of driver time per chunk against
 * 0.05ms of actual copying &mdash; nine tenths of a streaming frame's cost spent asking
 * the driver for memory that was handed straight back. Here an upload is a pointer bump
 * into memory that is mapped once at startup and never unmapped.
 *
 * <h2>Slots are what make reuse safe</h2>
 *
 * <p>Memory being copied out of must not be written again until the GPU is finished with
 * it. The ring is therefore divided into {@link #SLOTS} regions used round-robin, one per
 * frame, each with its own fence and command buffer. Reusing a slot waits on the fence it
 * was submitted with &mdash; but that submission is {@code SLOTS} frames old by then, so
 * the wait is a formality that costs nothing. This is what allows the submit itself to
 * stop blocking: correctness comes from the age of the slot rather than from stalling the
 * frame that filled it.
 *
 * <p>A frame that overruns its slot gets a refusal rather than a stall, and the caller
 * treats it exactly as it treats a full arena: keep the geometry already on the GPU and
 * upload again later. Dropping an upload is invisible; a stalled frame is not.
 */
final class StagingRing {

    private static final HeliosLog LOG = HeliosLog.of("StagingRing");

    /**
     * Regions in the ring, and so the number of frames a slot rests before reuse.
     * Three covers the deepest frame pipeline the backend runs with a slot to spare;
     * more would only hold host memory that is never touched.
     */
    static final int SLOTS = 3;

    /**
     * Bytes per slot.
     *
     * <p>Sized against the worst frame observed while streaming: twenty chunk uploads
     * plus six coarse sections, the largest of which are level-4 sections spanning 512
     * blocks. 32 MB leaves headroom over that without the ring becoming a meaningful
     * share of host memory, and overrunning it costs a deferred upload rather than a
     * failure.
     */
    private static final long SLOT_BYTES = 32L * 1024 * 1024;

    private final VulkanDevice device;

    private final long buffer;
    private final long memory;

    /** The whole ring, mapped once at construction and never unmapped. */
    private final ByteBuffer mapped;

    private final long[] fences = new long[SLOTS];
    private final VkCommandBuffer[] commands = new VkCommandBuffer[SLOTS];

    /** Whether a slot has been submitted and not yet waited on. */
    private final boolean[] inFlight = new boolean[SLOTS];

    private int slot;

    /** Bytes handed out of the current slot this frame. */
    private long used;

    /** Whether the current slot's command buffer is open and has copies recorded. */
    private boolean recording;

    /** Whether this frame's batch has already gone to the queue. */
    private boolean submitted;

    private long overruns;

    // ===============================================================
    // Construction
    // ===============================================================

    StagingRing(VulkanDevice device) {
        this.device = device;

        long size = SLOT_BYTES * SLOTS;
        try (MemoryStack stack = stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(size)
                    .usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);

            LongBuffer pBuffer = stack.mallocLong(1);
            check(vkCreateBuffer(device.logical(), bufferInfo, null, pBuffer),
                    "Creating the staging ring buffer");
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
                    "Allocating the staging ring memory");
            this.memory = pMemory.get(0);
            vkBindBufferMemory(device.logical(), buffer, memory, 0);

            PointerBuffer pData = stack.mallocPointer(1);
            check(vkMapMemory(device.logical(), memory, 0, size, 0, pData),
                    "Mapping the staging ring");
            this.mapped = memByteBuffer(pData.get(0), (int) size);

            /*
             * Coherent memory is required rather than merely preferred: without it every
             * upload would need an explicit flush of its written range, which is another
             * driver call per chunk and the cost this class exists to remove.
             */
            VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
            VkCommandBufferAllocateInfo cmdInfo = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandPool(device.commandPool())
                    .commandBufferCount(1);

            for (int i = 0; i < SLOTS; i++) {
                LongBuffer pFence = stack.mallocLong(1);
                check(vkCreateFence(device.logical(), fenceInfo, null, pFence),
                        "Creating a staging ring fence");
                fences[i] = pFence.get(0);

                PointerBuffer pCmd = stack.mallocPointer(1);
                check(vkAllocateCommandBuffers(device.logical(), cmdInfo, pCmd),
                        "Allocating a staging ring command buffer");
                commands[i] = new VkCommandBuffer(pCmd.get(0), device.logical());
            }
        }

        LOG.info("Staging ring ready ({} MB in {} slots)",
                size / (1024 * 1024), SLOTS);
    }

    // ===============================================================
    // The frame
    // ===============================================================

    /**
     * Moves to the next slot and makes it writable again, waiting on the submission it
     * was last used for.
     *
     * <p>That submission is {@link #SLOTS} frames old, so the fence has almost always
     * signalled long ago and this returns immediately. Call once per frame, before any
     * upload is recorded.
     */
    void beginFrame() {
        slot = (slot + 1) % SLOTS;
        used = 0;
        submitted = false;

        if (inFlight[slot]) {
            try (MemoryStack stack = stackPush()) {
                LongBuffer pFence = stack.longs(fences[slot]);
                vkWaitForFences(device.logical(), pFence, true, Long.MAX_VALUE);
                vkResetFences(device.logical(), pFence);
            }
            inFlight[slot] = false;
        }
    }

    /**
     * Copies bytes into the current slot and returns where they landed.
     *
     * @param source bytes to stage; its position and limit are left untouched.
     * @return the byte offset into {@link #buffer()} the bytes were written at, or
     *         {@code -1} if this frame has exhausted its slot.
     */
    long stage(ByteBuffer source) {
        int size = source.remaining();
        /*
         * Copy offsets must satisfy the tightest alignment of anything copied out of
         * here. Four covers both the vertex stride and 32-bit indices, and rounding up
         * costs at most three bytes of a 32 MB slot.
         */
        long offset = (used + 3L) & ~3L;
        if (offset + size > SLOT_BYTES) {
            overruns++;
            return -1;
        }
        used = offset + size;

        long absolute = (long) slot * SLOT_BYTES + offset;
        mapped.duplicate().position((int) absolute).put(source.duplicate());
        return absolute;
    }

    /**
     * @return the command buffer this frame's copies are recorded into, opening it on
     *         first use.
     */
    VkCommandBuffer commands() {
        if (submitted) {
            /*
             * Resetting a command buffer the GPU may still be executing is silent
             * corruption rather than an error, so recording after the frame's submit is
             * refused loudly. It means two flushes in one frame, which is what the LOD
             * path used to do before both upload paths were made to share one batch.
             */
            throw new IllegalStateException(
                    "Recording an upload after this frame's batch "
                            + "was already submitted; there is one batch per frame");
        }
        if (!recording) {
            try (MemoryStack stack = stackPush()) {
                vkResetCommandBuffer(commands[slot], 0);
                VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                        .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
                vkBeginCommandBuffer(commands[slot], beginInfo);
            }
            recording = true;
        }
        return commands[slot];
    }

    /** @return whether anything was recorded into this frame's command buffer. */
    boolean hasWork() {
        return recording;
    }

    /**
     * Submits this frame's copies without waiting for them.
     *
     * <p>The wait that used to happen here is what cost the render thread several
     * milliseconds in the middle of every streaming frame. It is not replaced by a
     * barrier: the meshes these copies fill are withheld from the draw list until the
     * following frame, by which point {@link #beginFrame} has waited on this very fence.
     * Deferring a chunk's first appearance by one frame is invisible; stalling to avoid
     * it was not.
     */
    void submit() {
        if (!recording) {
            return;
        }
        vkEndCommandBuffer(commands[slot]);
        try (MemoryStack stack = stackPush()) {
            VkSubmitInfo submit = VkSubmitInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                    .pCommandBuffers(stack.pointers(commands[slot]));
            check(vkQueueSubmit(device.graphicsQueue(), submit, fences[slot]),
                    "Submitting the staging ring batch");
        }
        inFlight[slot] = true;
        recording = false;
        submitted = true;
    }

    long buffer() {
        return buffer;
    }

    /** @return uploads refused for want of room in a slot, over the run. */
    long overruns() {
        return overruns;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    void destroy() {
        for (int i = 0; i < SLOTS; i++) {
            vkDestroyFence(device.logical(), fences[i], null);
            vkFreeCommandBuffers(device.logical(), device.commandPool(), commands[i]);
        }
        vkUnmapMemory(device.logical(), memory);
        vkDestroyBuffer(device.logical(), buffer, null);
        vkFreeMemory(device.logical(), memory, null);
        LOG.info("Staging ring destroyed");
    }
}
