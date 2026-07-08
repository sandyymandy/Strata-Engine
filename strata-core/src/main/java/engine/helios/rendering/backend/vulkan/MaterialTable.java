package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.util.HeliosLog;
import engine.helios.rendering.util.RenderInitException;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// MaterialTable
// ===============================================================

/**
 * The global material table: a storage buffer of packed material records the
 * geometry pass indexes by a per-vertex material index, bound through its own
 * descriptor set.
 *
 * <p>Each record is {@link #MATERIAL_STRIDE_BYTES} bytes and pairs a bindless
 * albedo texture slot with the remaining PBR channels, each expressed as either a
 * texture slot or a constant (a {@code -1} slot means "use the constant"). The
 * buffer is host-visible and rewritten wholesale when the material set is baked,
 * which happens rarely (startup, and whenever a pack reload changes materials),
 * so a device-local copy would not pay off.
 *
 * <p>The layout of a record matches the {@code Material} struct declared in
 * {@code geometry.frag} under std430: twelve 4-byte words in declaration order.
 * Package-scoped to the Vulkan backend.
 */
final class MaterialTable {

    private static final HeliosLog LOG = HeliosLog.of("Materials");

    /** Bytes per material record; twelve 4-byte words, a multiple of 16 for std430. */
    static final int MATERIAL_STRIDE_BYTES = 48;

    /** Maximum number of distinct materials the table can hold. */
    static final int MAX_MATERIALS = 1024;

    private final VulkanDevice device;

    private final VulkanBuffer buffer;
    private long descriptorSetLayout;
    private long descriptorPool;
    private long descriptorSet;

    private int materialCount = 0;

    // ===============================================================
    // Construction
    // ===============================================================

    MaterialTable(VulkanDevice device) {
        this.device = device;
        this.buffer = new VulkanBuffer(device,
                (long) MAX_MATERIALS * MATERIAL_STRIDE_BYTES,
                VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);

        createDescriptorLayout();
        createDescriptorPool();
        allocateDescriptorSet();
        writeDescriptor();

        LOG.status("Init", "Material table ready ({} max materials)", MAX_MATERIALS);
    }

    // ===============================================================
    // Descriptor Setup
    // ===============================================================

    private void createDescriptorLayout() {
        try (MemoryStack stack = stackPush()) {
            VkDescriptorSetLayoutBinding.Buffer binding = VkDescriptorSetLayoutBinding.calloc(1, stack);
            binding.get(0)
                    .binding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);

            VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(binding);
            LongBuffer p = stack.mallocLong(1);
            check(vkCreateDescriptorSetLayout(device.logical(), info, null, p),
                    "Creating the material descriptor set layout");
            this.descriptorSetLayout = p.get(0);
        }
    }

    private void createDescriptorPool() {
        try (MemoryStack stack = stackPush()) {
            VkDescriptorPoolSize.Buffer size = VkDescriptorPoolSize.calloc(1, stack);
            size.get(0).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1);

            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(size)
                    .maxSets(1);
            LongBuffer p = stack.mallocLong(1);
            check(vkCreateDescriptorPool(device.logical(), info, null, p),
                    "Creating the material descriptor pool");
            this.descriptorPool = p.get(0);
        }
    }

    private void allocateDescriptorSet() {
        try (MemoryStack stack = stackPush()) {
            VkDescriptorSetAllocateInfo info = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                    .descriptorPool(descriptorPool)
                    .pSetLayouts(stack.longs(descriptorSetLayout));
            LongBuffer p = stack.mallocLong(1);
            check(vkAllocateDescriptorSets(device.logical(), info, p),
                    "Allocating the material descriptor set");
            this.descriptorSet = p.get(0);
        }
    }

    private void writeDescriptor() {
        try (MemoryStack stack = stackPush()) {
            VkDescriptorBufferInfo.Buffer bufferInfo = VkDescriptorBufferInfo.calloc(1, stack);
            bufferInfo.get(0)
                    .buffer(buffer.handle())
                    .offset(0)
                    .range((long) MAX_MATERIALS * MATERIAL_STRIDE_BYTES);

            VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
            write.get(0)
                    .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(descriptorSet)
                    .dstBinding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(1)
                    .pBufferInfo(bufferInfo);
            vkUpdateDescriptorSets(device.logical(), write, null);
        }
    }

    // ===============================================================
    // Upload
    // ===============================================================

    /**
     * Uploads packed material records into the storage buffer.
     *
     * <p>The caller provides a buffer of {@code count * MATERIAL_STRIDE_BYTES}
     * bytes laid out to match the shader's {@code Material} struct. The bytes are
     * copied directly into the persistently-mapped SSBO memory.
     *
     * @param packed a buffer positioned at the start of the packed records.
     * @param count  the number of material records.
     */
    void upload(ByteBuffer packed, int count) {
        if (count > MAX_MATERIALS) {
            throw new RenderInitException(
                    "[Materials] - Error - " + count + " materials exceeds the "
                            + MAX_MATERIALS + " table capacity");
        }
        ByteBuffer mapped = buffer.mapped();
        mapped.clear();
        int bytes = count * MATERIAL_STRIDE_BYTES;
        for (int i = 0; i < bytes; i++) {
            mapped.put(i, packed.get(packed.position() + i));
        }
        this.materialCount = count;
        LOG.status("Upload", "Uploaded {} material records", count);
    }

    // ===============================================================
    // Access & Teardown
    // ===============================================================

    long descriptorSetLayout() {
        return descriptorSetLayout;
    }

    long descriptorSet() {
        return descriptorSet;
    }

    int materialCount() {
        return materialCount;
    }

    void destroy() {
        vkDestroyDescriptorPool(device.logical(), descriptorPool, null);
        vkDestroyDescriptorSetLayout(device.logical(), descriptorSetLayout, null);
        buffer.destroy();
        LOG.status("Shutdown", "Material table destroyed");
    }
}
