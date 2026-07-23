package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.util.HeliosLog;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// DeferredFrameResources
// ===============================================================

/**
 * Owns the descriptor pool, per-frame uniform buffers, descriptor sets, and the
 * shared sampler that bind the deferred pipelines to their inputs.
 *
 * <p>The camera and lighting uniform buffers are duplicated per frame-in-flight
 * so the CPU can write frame {@code N+1}'s uniforms while the GPU still reads
 * frame {@code N}'s. Their descriptor sets (geometry and lighting) are likewise
 * per-frame. The present set, which only samples the single HDR target, is
 * allocated once.
 *
 * <p>Uniform buffer <em>contents</em> are rewritten each frame through the
 * persistently-mapped {@link VulkanBuffer#mapped()}; the descriptor sets
 * themselves are written once at construction and again whenever the G-buffer is
 * recreated (via {@link #refreshGBufferBindings(GBuffer)}), since a resize
 * produces new image views. Package-scoped to the Vulkan backend.
 */
final class DeferredFrameResources {

    private static final HeliosLog LOG = HeliosLog.of("Deferred");

    /** Camera UBO size: a single mat4 view-projection. */
    static final int CAMERA_UBO_SIZE = 16 * Float.BYTES;

    /**
     * Lighting UBO size: mat4 invViewProjection + 4 vec4 (cameraPos,
     * sunDirection, sunColor, ambient) = 64 + 64 bytes.
     */
    static final int LIGHTING_UBO_SIZE = (16 + 16) * Float.BYTES;

    /** Bytes of one {@code VkDrawIndexedIndirectCommand} (5 x uint32). */
    static final int INDIRECT_CMD_SIZE = 5 * Integer.BYTES;

    /**
     * Maximum chunk draws recorded into one frame's indirect command buffer.
     * Sized well above any realistic visible chunk count; excess is clamped.
     */
    static final int MAX_INDIRECT_DRAWS = 32768;

    private final VulkanDevice device;
    private final DeferredPipelines pipelines;
    private final int framesInFlight;

    private long descriptorPool;
    private long sampler;

    private final VulkanBuffer[] cameraBuffers;
    private final VulkanBuffer[] lightingBuffers;

    /**
     * Host-visible indirect draw-command buffers, one per frame-in-flight so the
     * CPU can write frame {@code N+1}'s commands while the GPU still reads frame
     * {@code N}'s (the same double-buffering the uniform buffers use).
     */
    private final VulkanBuffer[] indirectBuffers;

    private final long[] geometrySets;
    private final long[] lightingSets;
    private long presentSet;

    // ===============================================================
    // Construction
    // ===============================================================

    DeferredFrameResources(VulkanDevice device, DeferredPipelines pipelines,
                           GBuffer gBuffer, int framesInFlight) {
        this.device = device;
        this.pipelines = pipelines;
        this.framesInFlight = framesInFlight;

        this.cameraBuffers = new VulkanBuffer[framesInFlight];
        this.lightingBuffers = new VulkanBuffer[framesInFlight];
        this.indirectBuffers = new VulkanBuffer[framesInFlight];
        this.geometrySets = new long[framesInFlight];
        this.lightingSets = new long[framesInFlight];

        for (int i = 0; i < framesInFlight; i++) {
            cameraBuffers[i] = new VulkanBuffer(device, CAMERA_UBO_SIZE,
                    VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
            lightingBuffers[i] = new VulkanBuffer(device, LIGHTING_UBO_SIZE,
                    VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
            indirectBuffers[i] = new VulkanBuffer(device,
                    (long) MAX_INDIRECT_DRAWS * INDIRECT_CMD_SIZE,
                    VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT);
        }

        createSampler();
        createDescriptorPool();
        allocateDescriptorSets();
        writeUniformBindings();
        refreshGBufferBindings(gBuffer);

        LOG.status("Init", "Deferred frame resources ready ({} frames in flight)", framesInFlight);
    }

    // ===============================================================
    // Sampler
    // ===============================================================

    /**
     * Creates a clamp-to-edge nearest/linear sampler shared by every G-buffer
     * and HDR read. G-buffer sampling is 1:1 with the framebuffer, so linear
     * filtering with no mips is sufficient and cheap.
     */
    private void createSampler() {
        try (MemoryStack stack = stackPush()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(VK_FILTER_LINEAR)
                    .minFilter(VK_FILTER_LINEAR)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .anisotropyEnable(false)
                    .minLod(0.0f)
                    .maxLod(0.0f)
                    .borderColor(VK_BORDER_COLOR_FLOAT_OPAQUE_BLACK)
                    .unnormalizedCoordinates(false);
            LongBuffer p = stack.mallocLong(1);
            check(vkCreateSampler(device.logical(), info, null, p),
                    "Creating the deferred G-buffer sampler");
            this.sampler = p.get(0);
        }
    }

    // ===============================================================
    // Descriptor Pool & Sets
    // ===============================================================

    /**
     * Creates a pool sized for all per-frame sets: geometry (1 UBO each),
     * lighting (4 samplers + 1 UBO each), plus the single present set (1 sampler).
     */
    private void createDescriptorPool() {
        try (MemoryStack stack = stackPush()) {
            int uboCount = framesInFlight * 2;                 // camera + lighting per frame
            int samplerCount = framesInFlight * 4 + 1;         // 4 G-buffer per frame + 1 HDR
            int maxSets = framesInFlight * 2 + 1;

            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(2, stack);
            sizes.get(0)
                    .type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .descriptorCount(uboCount);
            sizes.get(1)
                    .type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(samplerCount);

            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(sizes)
                    .maxSets(maxSets);

            LongBuffer p = stack.mallocLong(1);
            check(vkCreateDescriptorPool(device.logical(), info, null, p),
                    "Creating the deferred descriptor pool");
            this.descriptorPool = p.get(0);
        }
    }

    private void allocateDescriptorSets() {
        try (MemoryStack stack = stackPush()) {
            for (int i = 0; i < framesInFlight; i++) {
                geometrySets[i] = allocateSet(pipelines.geometrySetLayout(), stack);
                lightingSets[i] = allocateSet(pipelines.lightingSetLayout(), stack);
            }
            this.presentSet = allocateSet(pipelines.presentSetLayout(), stack);
        }
    }

    private long allocateSet(long layout, MemoryStack stack) {
        VkDescriptorSetAllocateInfo info = VkDescriptorSetAllocateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                .descriptorPool(descriptorPool)
                .pSetLayouts(stack.longs(layout));
        LongBuffer p = stack.mallocLong(1);
        check(vkAllocateDescriptorSets(device.logical(), info, p),
                "Allocating a deferred descriptor set");
        return p.get(0);
    }

    // ===============================================================
    // Descriptor Writes
    // ===============================================================

    /**
     * Writes the UBO bindings that never change: the camera UBO into each
     * geometry set and the lighting UBO into each lighting set.
     */
    private void writeUniformBindings() {
        try (MemoryStack stack = stackPush()) {
            for (int i = 0; i < framesInFlight; i++) {
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(2, stack);

                VkDescriptorBufferInfo.Buffer camInfo = VkDescriptorBufferInfo.calloc(1, stack);
                camInfo.get(0).buffer(cameraBuffers[i].handle()).offset(0).range(CAMERA_UBO_SIZE);
                writes.get(0)
                        .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstSet(geometrySets[i])
                        .dstBinding(0)
                        .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                        .descriptorCount(1)
                        .pBufferInfo(camInfo);

                VkDescriptorBufferInfo.Buffer lightInfo = VkDescriptorBufferInfo.calloc(1, stack);
                lightInfo.get(0).buffer(lightingBuffers[i].handle()).offset(0).range(LIGHTING_UBO_SIZE);
                writes.get(1)
                        .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstSet(lightingSets[i])
                        .dstBinding(4)
                        .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                        .descriptorCount(1)
                        .pBufferInfo(lightInfo);

                vkUpdateDescriptorSets(device.logical(), writes, null);
            }
        }
    }

    /**
     * Writes (or rewrites) the image-sampler bindings that depend on the current
     * G-buffer image views: the four G-buffer targets into each lighting set and
     * the HDR target into the present set. Called at construction and after every
     * swapchain/G-buffer recreation.
     *
     * @param gBuffer the current G-buffer whose views to bind.
     */
    void refreshGBufferBindings(GBuffer gBuffer) {
        try (MemoryStack stack = stackPush()) {
            long[] gViews = {
                    gBuffer.albedo().view(),
                    gBuffer.normal().view(),
                    gBuffer.material().view(),
                    gBuffer.depth().view()
            };

            for (int i = 0; i < framesInFlight; i++) {
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(4, stack);
                for (int b = 0; b < 4; b++) {
                    VkDescriptorImageInfo.Buffer imageInfo = VkDescriptorImageInfo.calloc(1, stack);
                    imageInfo.get(0)
                            .sampler(sampler)
                            .imageView(gViews[b])
                            .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    writes.get(b)
                            .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                            .dstSet(lightingSets[i])
                            .dstBinding(b)
                            .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                            .descriptorCount(1)
                            .pImageInfo(imageInfo);
                }
                vkUpdateDescriptorSets(device.logical(), writes, null);
            }

            VkWriteDescriptorSet.Buffer presentWrite = VkWriteDescriptorSet.calloc(1, stack);
            VkDescriptorImageInfo.Buffer hdrInfo = VkDescriptorImageInfo.calloc(1, stack);
            hdrInfo.get(0)
                    .sampler(sampler)
                    .imageView(gBuffer.light().view())
                    .imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            presentWrite.get(0)
                    .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(presentSet)
                    .dstBinding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .pImageInfo(hdrInfo);
            vkUpdateDescriptorSets(device.logical(), presentWrite, null);
        }
    }

    // ===============================================================
    // Access
    // ===============================================================

    VulkanBuffer cameraBuffer(int frame) {
        return cameraBuffers[frame];
    }

    VulkanBuffer lightingBuffer(int frame) {
        return lightingBuffers[frame];
    }

    VulkanBuffer indirectBuffer(int frame) {
        return indirectBuffers[frame];
    }

    long geometrySet(int frame) {
        return geometrySets[frame];
    }

    long lightingSet(int frame) {
        return lightingSets[frame];
    }

    long presentSet() {
        return presentSet;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    void destroy() {
        for (int i = 0; i < framesInFlight; i++) {
            cameraBuffers[i].destroy();
            lightingBuffers[i].destroy();
            indirectBuffers[i].destroy();
        }
        vkDestroySampler(device.logical(), sampler, null);
        vkDestroyDescriptorPool(device.logical(), descriptorPool, null);
        LOG.status("Shutdown", "Deferred frame resources destroyed");
    }
}
