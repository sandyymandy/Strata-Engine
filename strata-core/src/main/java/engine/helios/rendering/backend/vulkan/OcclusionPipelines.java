package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.rendering.shader.ShaderStage;
import engine.helios.rendering.util.HeliosLog;
import engine.strata.api.registry.Identifier;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.LongBuffer;

import static engine.helios.rendering.backend.vulkan.VkCheck.check;
import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.vulkan.VK10.*;

// ===============================================================
// OcclusionPipelines
// ===============================================================

/**
 * Owns the three compute pipelines that drive GPU occlusion culling, along with
 * their descriptor-set and pipeline layouts:
 *
 * <ul>
 *   <li><b>Hi-Z seed</b> &mdash; copies scene depth into Hi-Z mip 0.</li>
 *   <li><b>Hi-Z reduce</b> &mdash; builds each coarser Hi-Z level by 2x2 max.</li>
 *   <li><b>Chunk cull</b> &mdash; the two-phase draw-command generator that gates
 *       candidates on the persistent visibility flag (phase 1) and the fresh Hi-Z
 *       occlusion test (phase 2).</li>
 * </ul>
 *
 * <p>These pipelines are independent of the swapchain/G-buffer resolution, so they
 * are built once at initialization and outlive resize. Only the descriptor
 * <em>sets</em> that bind resolution-dependent images are rewritten on resize, and
 * those live in {@link OcclusionResources}. Package-scoped to the Vulkan backend.
 */
final class OcclusionPipelines {

    private static final HeliosLog LOG = HeliosLog.of("Occlusion");

    /** Push-constant size of the chunk-cull stage (view-projection + parameters). */
    static final int CULL_PUSH_SIZE = 96;

    /** Push-constant size of the Hi-Z seed stage (ivec2 destination size). */
    static final int SEED_PUSH_SIZE = 8;

    /** Push-constant size of the Hi-Z reduce stage (ivec2 source + ivec2 dest size). */
    static final int REDUCE_PUSH_SIZE = 16;

    private final VulkanDevice device;

    private long seedSetLayout;
    private long reduceSetLayout;
    private long cullSetLayout;

    private long seedPipelineLayout;
    private long reducePipelineLayout;
    private long cullPipelineLayout;

    private long seedPipeline;
    private long reducePipeline;
    private long cullPipeline;

    // ===============================================================
    // Construction
    // ===============================================================

    OcclusionPipelines(VulkanDevice device, VulkanShaderModules shaderModules) {
        this.device = device;
        createSetLayouts();
        createPipelineLayouts();
        createPipelines(shaderModules);
        LOG.info("Occlusion compute pipelines built");
    }

    // ===============================================================
    // Descriptor Set Layouts
    // ===============================================================

    private void createSetLayouts() {
        try (MemoryStack stack = stackPush()) {
            // Hi-Z seed: binding 0 depth sampler, binding 1 destination storage image.
            VkDescriptorSetLayoutBinding.Buffer seed = VkDescriptorSetLayoutBinding.calloc(2, stack);
            seed.get(0).binding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            seed.get(1).binding(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            this.seedSetLayout = createSetLayout(seed, stack);

            // Hi-Z reduce: binding 0 source storage image, binding 1 destination storage image.
            VkDescriptorSetLayoutBinding.Buffer reduce = VkDescriptorSetLayoutBinding.calloc(2, stack);
            for (int i = 0; i < 2; i++) {
                reduce.get(i).binding(i)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            this.reduceSetLayout = createSetLayout(reduce, stack);

            // Chunk cull: bindings 0-4 storage buffers, binding 5 Hi-Z sampler.
            VkDescriptorSetLayoutBinding.Buffer cull = VkDescriptorSetLayoutBinding.calloc(6, stack);
            for (int i = 0; i < 5; i++) {
                cull.get(i).binding(i)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            cull.get(5).binding(5)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            this.cullSetLayout = createSetLayout(cull, stack);
        }
    }

    private long createSetLayout(VkDescriptorSetLayoutBinding.Buffer bindings, MemoryStack stack) {
        VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                .pBindings(bindings);
        LongBuffer p = stack.mallocLong(1);
        check(vkCreateDescriptorSetLayout(device.logical(), info, null, p),
                "Creating an occlusion descriptor set layout");
        return p.get(0);
    }

    // ===============================================================
    // Pipeline Layouts
    // ===============================================================

    private void createPipelineLayouts() {
        try (MemoryStack stack = stackPush()) {
            this.seedPipelineLayout = createPipelineLayout(seedSetLayout, SEED_PUSH_SIZE, stack);
            this.reducePipelineLayout = createPipelineLayout(reduceSetLayout, REDUCE_PUSH_SIZE, stack);
            this.cullPipelineLayout = createPipelineLayout(cullSetLayout, CULL_PUSH_SIZE, stack);
        }
    }

    private long createPipelineLayout(long setLayout, int pushSize, MemoryStack stack) {
        VkPushConstantRange.Buffer push = VkPushConstantRange.calloc(1, stack);
        push.get(0).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).offset(0).size(pushSize);

        VkPipelineLayoutCreateInfo info = VkPipelineLayoutCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                .pSetLayouts(stack.longs(setLayout))
                .pPushConstantRanges(push);
        LongBuffer p = stack.mallocLong(1);
        check(vkCreatePipelineLayout(device.logical(), info, null, p),
                "Creating an occlusion pipeline layout");
        return p.get(0);
    }

    // ===============================================================
    // Pipelines
    // ===============================================================

    private void createPipelines(VulkanShaderModules modules) {
        this.seedPipeline = buildComputePipeline(modules,
                Identifier.of("strata", "occlusion/hiz_seed"), seedPipelineLayout);
        this.reducePipeline = buildComputePipeline(modules,
                Identifier.of("strata", "occlusion/hiz_reduce"), reducePipelineLayout);
        this.cullPipeline = buildComputePipeline(modules,
                Identifier.of("strata", "occlusion/chunk_cull"), cullPipelineLayout);
    }

    private long buildComputePipeline(VulkanShaderModules modules, Identifier shader, long layout) {
        long module = modules.build(shader, ShaderStage.COMPUTE);
        try (MemoryStack stack = stackPush()) {
            VkPipelineShaderStageCreateInfo stage = VkPipelineShaderStageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_COMPUTE_BIT)
                    .module(module)
                    .pName(stack.UTF8("main"));

            VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack)
                    .sType(VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO)
                    .stage(stage)
                    .layout(layout);

            LongBuffer p = stack.mallocLong(1);
            check(vkCreateComputePipelines(device.logical(), NULL, info, null, p),
                    "Creating the " + shader + " compute pipeline");
            modules.destroy(module);
            return p.get(0);
        }
    }

    // ===============================================================
    // Access
    // ===============================================================

    long seedSetLayout() {
        return seedSetLayout;
    }

    long reduceSetLayout() {
        return reduceSetLayout;
    }

    long cullSetLayout() {
        return cullSetLayout;
    }

    long seedPipelineLayout() {
        return seedPipelineLayout;
    }

    long reducePipelineLayout() {
        return reducePipelineLayout;
    }

    long cullPipelineLayout() {
        return cullPipelineLayout;
    }

    long seedPipeline() {
        return seedPipeline;
    }

    long reducePipeline() {
        return reducePipeline;
    }

    long cullPipeline() {
        return cullPipeline;
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    void destroy() {
        vkDestroyPipeline(device.logical(), seedPipeline, null);
        vkDestroyPipeline(device.logical(), reducePipeline, null);
        vkDestroyPipeline(device.logical(), cullPipeline, null);

        vkDestroyPipelineLayout(device.logical(), seedPipelineLayout, null);
        vkDestroyPipelineLayout(device.logical(), reducePipelineLayout, null);
        vkDestroyPipelineLayout(device.logical(), cullPipelineLayout, null);

        vkDestroyDescriptorSetLayout(device.logical(), seedSetLayout, null);
        vkDestroyDescriptorSetLayout(device.logical(), reduceSetLayout, null);
        vkDestroyDescriptorSetLayout(device.logical(), cullSetLayout, null);

        LOG.info("Occlusion compute pipelines destroyed");
    }
}
