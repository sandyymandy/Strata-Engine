package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.rendering.frame.BonePalette;
import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.FloatBuffer;
import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// BonePaletteBuffer
// ===============================================================

/**
 * The frame's bone matrices on the GPU: one host-mapped storage buffer per frame
 * in flight, bound to the skinned pipeline as set 3.
 *
 * <p>Host-mapped rather than staged for the reason the UI pass is: the whole
 * palette is rewritten every frame, and a staging transfer per frame on the
 * graphics queue races frame recording. One buffer per frame in flight so the
 * CPU can fill frame {@code N+1} while the GPU still reads frame {@code N}.
 *
 * <p>A slot is {@link BonePalette#BYTES_PER_BONE} bytes holding three
 * {@code vec4} rows &mdash; a {@code mat3x4} under std430. See {@link BonePalette}
 * for why it is rows and not columns.
 *
 * <p>The set is its own rather than an extension of set 0, because set 0's layout
 * is shared with every other pipeline and widening it would touch all of them for
 * one consumer. Package-scoped to the Vulkan backend.
 */
final class BonePaletteBuffer {

    private static final HeliosLog LOG = HeliosLog.of("BonePalette");

    private static final long BUFFER_BYTES =
            (long) BonePalette.MAX_BONES * BonePalette.BYTES_PER_BONE;

    private final VulkanDevice device;
    private final int framesInFlight;

    private final VulkanBuffer[] buffers;
    private final long[] descriptorSets;

    private long descriptorSetLayout;
    private long descriptorPool;

    // ===============================================================
    // Construction
    // ===============================================================

    BonePaletteBuffer(VulkanDevice device, int framesInFlight) {
        this.device = device;
        this.framesInFlight = framesInFlight;
        this.buffers = new VulkanBuffer[framesInFlight];
        this.descriptorSets = new long[framesInFlight];

        for (int i = 0; i < framesInFlight; i++) {
            buffers[i] = new VulkanBuffer(device, BUFFER_BYTES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        }

        createDescriptorLayout();
        createDescriptorPool();
        allocateDescriptorSets();

        LOG.info("Bone palette ready ({} frames, {} bones each)",
                framesInFlight, BonePalette.MAX_BONES);
    }

    private void createDescriptorLayout() {
        try (MemoryStack stack = stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer binding =
                    VkDescriptorSetLayoutBinding.calloc(1, stack);
            binding.get(0)
                    .binding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_VERTEX_BIT);

            VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(binding);
            LongBuffer p = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(device.logical(), info, null, p),
                    "Creating the bone palette descriptor set layout");
            this.descriptorSetLayout = p.get(0);
        }
    }

    private void createDescriptorPool() {
        try (MemoryStack stack = stackPush()) {
            VkDescriptorPoolSize.Buffer size = VkDescriptorPoolSize.calloc(1, stack);
            size.get(0)
                    .type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(framesInFlight);

            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(size)
                    .maxSets(framesInFlight);
            LongBuffer p = stack.mallocLong(1);
            check(vkCreateDescriptorPool(device.logical(), info, null, p),
                    "Creating the bone palette descriptor pool");
            this.descriptorPool = p.get(0);
        }
    }

    private void allocateDescriptorSets() {
        try (MemoryStack stack = stackPush()) {
            for (int i = 0; i < framesInFlight; i++) {
                VkDescriptorSetAllocateInfo info = VkDescriptorSetAllocateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                        .descriptorPool(descriptorPool)
                        .pSetLayouts(stack.longs(descriptorSetLayout));
                LongBuffer p = stack.mallocLong(1);
                check(vkAllocateDescriptorSets(device.logical(), info, p),
                        "Allocating a bone palette descriptor set");
                descriptorSets[i] = p.get(0);

                VkDescriptorBufferInfo.Buffer bufferInfo = VkDescriptorBufferInfo.calloc(1, stack);
                bufferInfo.get(0).buffer(buffers[i].handle()).offset(0).range(BUFFER_BYTES);

                VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
                write.get(0)
                        .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstSet(descriptorSets[i])
                        .dstBinding(0)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .descriptorCount(1)
                        .pBufferInfo(bufferInfo);
                vkUpdateDescriptorSets(device.logical(), write, null);
            }
        }
    }

    // ===============================================================
    // Upload
    // ===============================================================

    /**
     * Copies the frame's filled slots into mapped memory. Host-coherent, so
     * nothing is flushed and nothing is submitted.
     *
     * @param frame   the frame-in-flight index.
     * @param palette the frame's palette.
     */
    void upload(int frame, BonePalette palette) {
        int floats = palette.size() * BonePalette.FLOATS_PER_BONE;
        if (floats == 0) {
            return;
        }
        FloatBuffer mapped = buffers[frame].mapped().asFloatBuffer();
        mapped.put(palette.floats(), 0, floats);
    }

    // ===============================================================
    // Access & Teardown
    // ===============================================================

    long descriptorSetLayout() {
        return descriptorSetLayout;
    }

    long descriptorSet(int frame) {
        return descriptorSets[frame];
    }

    void destroy() {
        vkDestroyDescriptorPool(device.logical(), descriptorPool, null);
        vkDestroyDescriptorSetLayout(device.logical(), descriptorSetLayout, null);
        for (VulkanBuffer buffer : buffers) {
            if (buffer != null) {
                buffer.destroy();
            }
        }
        LOG.info("Bone palette destroyed");
    }
}
